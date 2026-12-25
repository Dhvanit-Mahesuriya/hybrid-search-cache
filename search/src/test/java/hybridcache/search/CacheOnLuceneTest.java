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
import hybridcache.core.Scoring;
import hybridcache.core.SmallEntryCache;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * fresh search. Once with one statistics epoch per seed, once with many.
 */
class CacheOnLuceneTest {
    static final int QUERIES = 12;
    static final int RRF_K = 60;

    /** What one seed did. The test means little unless entries survive many changes and many are deleted. */
    private record Counts(long changes, long hits, long misses, long keptAlthoughMatching, long deleted, long evicted,
                          long epochs, long outdated, long outdatedAndWrong) {
        Counts plus(Counts o) {
            return new Counts(changes + o.changes, hits + o.hits, misses + o.misses, keptAlthoughMatching + o.keptAlthoughMatching,
                    deleted + o.deleted, evicted + o.evicted, epochs + o.epochs, outdated + o.outdated,
                    outdatedAndWrong + o.outdatedAndWrong);
        }
    }

    @Test
    void everyAnswerEqualsAFreshSearch() throws Exception {
        List<Run> runs = new ArrayList<>();
        for (long seed = 101; seed <= 120; seed++) {
            runs.add(new Run(seed, 5_500, Long.MAX_VALUE));
        }
        Counts total = runAll(runs);
        System.out.printf("  answers from the cache, all correct           %,10d%n", total.hits());
        System.out.printf("  answers after a new search                    %,10d%n", total.misses());
        System.out.printf("  of the first line: changed product matches    %,10d%n", total.keptAlthoughMatching());
        System.out.printf("  entries deleted by a change                   %,10d%n", total.deleted());
        System.out.printf("  entries evicted                               %,10d%n", total.evicted());
        assertEquals(0, total.outdated());
        assertTrue(total.changes() >= 100_000);
        assertTrue(total.hits() > 500_000 && total.keptAlthoughMatching() > 20_000 && total.deleted() > 50_000
                && total.evicted() > 50_000, "the run is too easy");
    }

    /** Each of the four sizes with each of the four epoch lengths. A new epoch starts in the middle of the changes. */
    @Test
    void everyAnswerIsRightAcrossManyEpochs() throws Exception {
        List<Run> runs = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            runs.add(new Run(201 + i, 2_000, List.of(1L, 7L, 50L, 400L).get(i / 4)));
        }
        Counts total = runAll(runs);
        System.out.printf("  epochs                                        %,10d%n", total.epochs());
        System.out.printf("  answers from the cache, all correct           %,10d%n", total.hits());
        System.out.printf("  answers after a new search                    %,10d%n", total.misses());
        System.out.printf("  of these, the entry was of an older epoch     %,10d%n", total.outdated());
        System.out.printf("  of these, its answer would have been wrong    %,10d%n", total.outdatedAndWrong());
        assertTrue(total.epochs() > 5_000 && total.hits() > 50_000 && total.outdated() > 10_000
                && total.outdatedAndWrong() > 500, "the run is too easy");
    }

    private static Counts runAll(List<Run> runs) throws Exception {
        Counts total = new Counts(0, 0, 0, 0, 0, 0, 0, 0, 0);
        try (ExecutorService threads = Executors.newFixedThreadPool(4)) {
            List<Callable<Counts>> calls = new ArrayList<>();
            runs.forEach(run -> calls.add(run::run));
            for (Future<Counts> result : threads.invokeAll(calls)) {
                total = total.plus(result.get());
            }
        }
        System.out.printf("%,d product changes with %d seeds; after each one, %d queries compared with a fresh search%n",
                total.changes(), runs.size(), QUERIES);
        return total;
    }

    /** One seed: its own index, cache and random numbers, so seeds can run at the same time. */
    private static final class Run {
        private final long seed;
        private final int changes;
        private final long changesPerEpoch;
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
        private long outdated = 0;

        Run(long seed, int changes, long changesPerEpoch) {
            this.seed = seed;
            this.changes = changes;
            this.changesPerEpoch = changesPerEpoch;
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
            try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, changesPerEpoch)) {
                long seq = 0;
                for (long id = 1; id <= products; id++) {
                    ShopProduct p = randomProduct(id);
                    live.put(id, p);
                    catalog.upsert(++seq, p);
                }
                catalog.startEpoch();
                Scoring scoring = catalog.scoring();
                epochStarted = true;
                BruteForceOracle oracle = new BruteForceOracle(scoring);
                // Every entry counts as one byte. Every third seed has room for only 8 of the 12 queries.
                SmallEntryCache cache = new SmallEntryCache(new CacheConfig(topK, depthL, 0, RRF_K, RefillPolicy.LAZY),
                        catalog, scoring, seed % 3 == 0 ? 8 : 1_000, entry -> 1, (key, why) -> {
                            switch (why) {
                                case CHANGED -> deleted++;
                                case EVICTED -> evicted++;
                                case OUTDATED -> outdated++;
                            }
                        });
                List<Query> queries = new ArrayList<>();
                for (int q = 0; q < QUERIES; q++) {
                    queries.add(randomQuery("q" + q));
                }
                long keptAlthoughMatching = 0;
                long outdatedAndWrong = 0;
                Map<String, List<Long>> lastAnswer = new HashMap<>();
                for (int i = 0; i < changes; i++) {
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
                        long outdatedBefore = outdated;
                        assertEquals(fresh, cache.get(query), "seed=" + seed + " change " + i + " " + change + " " + query);
                        if (cache.stats().hits() > hits && (matches(scoring, query, before) || matches(scoring, query, after))) {
                            keptAlthoughMatching++;
                        }
                        List<Long> last = lastAnswer.put(query.key(), fresh);
                        if (outdated > outdatedBefore && !fresh.equals(last)) {
                            outdatedAndWrong++;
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
                return new Counts(changes, cache.stats().hits(), cache.stats().misses(), keptAlthoughMatching, deleted, evicted,
                        catalog.epoch(), outdated, outdatedAndWrong);
            }
        }

        private static boolean matches(Scoring scoring, Query query, Product p) {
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
