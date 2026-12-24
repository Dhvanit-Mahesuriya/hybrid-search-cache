package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.check.BruteForceOracle;
import hybridcache.core.CacheConfig;
import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.core.SmallEntryCache;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/**
 * Small entries only, on real Lucene searches: after every single product change, every answer of the cache must equal a
 * fresh search. One statistics epoch per seed; several epochs follow in step 5 of M3.
 */
class CacheOnLuceneTest {
    static final int SEEDS = 20;
    static final int CHANGES = 5_500;
    static final int QUERIES = 12;
    static final int RRF_K = 60;

    /** What one seed did. The test means little unless entries survive many changes and many are deleted. */
    private record Counts(long changes, long hits, long misses, long keptAlthoughMatching, long deleted, long evicted) {
        Counts plus(Counts o) {
            return new Counts(changes + o.changes, hits + o.hits, misses + o.misses, keptAlthoughMatching + o.keptAlthoughMatching,
                    deleted + o.deleted, evicted + o.evicted);
        }
    }

    @Test
    void everyAnswerEqualsAFreshSearch() throws Exception {
        Counts total = new Counts(0, 0, 0, 0, 0, 0);
        try (ExecutorService threads = Executors.newFixedThreadPool(4)) {
            List<Callable<Counts>> runs = new ArrayList<>();
            for (long seed = 101; seed < 101 + SEEDS; seed++) {
                long s = seed;
                runs.add(() -> new Run(s).run());
            }
            for (Future<Counts> run : threads.invokeAll(runs)) {
                total = total.plus(run.get());
            }
        }
        System.out.printf("%,d product changes with %d seeds; after each one, %d queries compared with a fresh search%n",
                total.changes(), SEEDS, QUERIES);
        System.out.printf("  answers from the cache, all correct           %,10d%n", total.hits());
        System.out.printf("  answers after a new search                    %,10d%n", total.misses());
        System.out.printf("  of the first line: changed product matches    %,10d%n", total.keptAlthoughMatching());
        System.out.printf("  entries deleted by a change                   %,10d%n", total.deleted());
        System.out.printf("  entries evicted                               %,10d%n", total.evicted());
        assertTrue(total.changes() >= 100_000);
        assertTrue(total.hits() > 500_000 && total.keptAlthoughMatching() > 20_000 && total.deleted() > 50_000
                && total.evicted() > 50_000, "the run is too easy");
    }

    /** One seed: its own index, cache and random numbers, so seeds can run at the same time. */
    private static final class Run {
        private final long seed;
        private final Random random;
        private final int topK;
        private final int depthL;
        private final int products;
        private final TextAnalysis analysis = new TextAnalysis();
        private final TreeMap<Long, ShopProduct> live = new TreeMap<>();
        private final List<float[]> vectors = new ArrayList<>();
        private boolean epochStarted = false;
        private long deleted = 0;
        private long evicted = 0;

        Run(long seed) {
            this.seed = seed;
            this.random = new Random(seed);
            int[] size = List.of(new int[] {3, 5, 60}, new int[] {5, 10, 100}, new int[] {10, 20, 150},
                    new int[] {10, 100, 300}).get((int) (seed % 4));
            this.topK = size[0];
            this.depthL = size[1];
            this.products = size[2];
            for (int i = 0; i < 40; i++) {
                vectors.add(unit(random));
            }
        }

        Counts run() throws Exception {
            try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
                long seq = 0;
                for (long id = 1; id <= products; id++) {
                    ShopProduct p = randomProduct(id);
                    live.put(id, p);
                    catalog.upsert(++seq, p);
                }
                LuceneScoring scoring = new LuceneScoring(catalog.startEpoch());
                epochStarted = true;
                BruteForceOracle oracle = new BruteForceOracle(scoring);
                // Every entry counts as one byte. Every third seed has room for only 8 of the 12 queries.
                SmallEntryCache cache = new SmallEntryCache(new CacheConfig(topK, depthL, 0, RRF_K, RefillPolicy.LAZY),
                        catalog, scoring, seed % 3 == 0 ? 8 : 1_000, entry -> 1, (key, why) -> {
                            if (why == SmallEntryCache.Removal.CHANGED) {
                                deleted++;
                            } else {
                                evicted++;
                            }
                        });
                List<Query> queries = new ArrayList<>();
                for (int q = 0; q < QUERIES; q++) {
                    queries.add(randomQuery("q" + q));
                }
                long keptAlthoughMatching = 0;
                for (int i = 0; i < CHANGES; i++) {
                    long id = 1 + random.nextInt(products * 5 / 4); // some IDs are not live
                    ShopProduct old = live.get(id);
                    Product before = old == null ? null : old.analyzed(analysis);
                    Change change;
                    if (random.nextInt(5) == 0) {
                        live.remove(id);
                        catalog.delete(++seq, id);
                        change = new Change.Delete(seq, id);
                    } else {
                        ShopProduct p = old == null ? randomProduct(id) : changed(old);
                        live.put(id, p);
                        catalog.upsert(++seq, p);
                        change = new Change.Upsert(seq, p.analyzed(analysis));
                    }
                    Product after = change instanceof Change.Upsert u ? u.product() : null;
                    cache.apply(change, before);
                    // In a fixed order, a cache with room for 8 of 12 queries would always evict the one needed next.
                    Collections.shuffle(queries, random);
                    for (Query query : queries) {
                        List<Long> fresh = Rrf.fuse(ids(catalog.search(query, ListKind.TEXT, depthL)),
                                ids(catalog.search(query, ListKind.VECTOR, depthL)), depthL, topK, RRF_K);
                        long hits = cache.stats().hits();
                        assertEquals(fresh, cache.get(query), "seed=" + seed + " change " + i + " " + change + " " + query);
                        if (cache.stats().hits() > hits && (matches(scoring, query, before) || matches(scoring, query, after))) {
                            keptAlthoughMatching++;
                        }
                    }
                    if (i % 50 == 0) { // a second opinion with its own sorting, filter and RRF
                        List<Product> all = live.values().stream().map(p -> p.analyzed(analysis)).toList();
                        for (Query query : queries) {
                            assertEquals(oracle.freshTopK(all, query, depthL, topK, RRF_K), cache.get(query),
                                    "independent check, seed=" + seed + " change " + i);
                        }
                    }
                }
                return new Counts(CHANGES, cache.stats().hits(), cache.stats().misses(), keptAlthoughMatching, deleted, evicted);
            }
        }

        private static boolean matches(LuceneScoring scoring, Query query, Product p) {
            return p != null && query.filter().passes(p) && scoring.score(ListKind.TEXT, query, p).isPresent();
        }

        private ShopProduct changed(ShopProduct p) {
            return switch (random.nextInt(5)) {
                case 0 -> new ShopProduct(p.id(), p.text(), p.vector(), random.nextInt(20), p.category());
                case 1 -> new ShopProduct(p.id(), p.text(), p.vector(), p.priceCents(), random.nextInt(4));
                case 2 -> new ShopProduct(p.id(), randomText(4), p.vector(), p.priceCents(), p.category());
                case 3 -> new ShopProduct(p.id(), p.text(), anyVector(), p.priceCents(), p.category());
                default -> randomProduct(p.id());
            };
        }

        private ShopProduct randomProduct(long id) {
            return new ShopProduct(id, randomText(4), anyVector(), random.nextInt(20), random.nextInt(4));
        }

        private Query randomQuery(String key) {
            String text = randomText(3);
            int category = random.nextInt(3) == 0 ? 1 + random.nextInt(3) : Filter.ANY_CATEGORY;
            boolean anyPrice = random.nextInt(2) == 0;
            long min = random.nextInt(12);
            Filter filter = new Filter(category, anyPrice ? Long.MIN_VALUE : min, anyPrice ? Long.MAX_VALUE : min + 8);
            return new Query(key, analysis.queryTerms(text), anyVector(), filter);
        }

        /** Few words, so many products match and many scores are equal. "w0" enters only after the epoch started. */
        private String randomText(int maxWords) {
            StringBuilder text = new StringBuilder();
            for (int i = 1 + random.nextInt(maxWords); i > 0; i--) {
                boolean fresh = epochStarted && random.nextInt(30) == 0;
                text.append("w").append(fresh ? 0 : (int) Math.pow(25, random.nextDouble())).append(' ');
            }
            return text.toString();
        }

        private float[] anyVector() {
            return vectors.get(random.nextInt(vectors.size()));
        }

        private static float[] unit(Random random) {
            double angle = random.nextDouble() * 2 * Math.PI;
            return new float[] {(float) Math.cos(angle), (float) Math.sin(angle)};
        }

        private static List<Long> ids(List<ScoredId> list) {
            return list.stream().map(ScoredId::productId).toList();
        }
    }
}
