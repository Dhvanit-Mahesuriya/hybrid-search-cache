package hybridcache.search;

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
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.SplittableRandom;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

/**
 * Step 6 of M3: the cache on real products and queries (D16, "Replay"). Prices, filters, popularity and changes are
 * simulated, because ESCI has none. Every answer of the cache is compared with a fresh Lucene search.
 */
final class EsciReplay {
    private static final int TOP_K = 10;
    private static final int DEPTH_L = 100;
    private static final int RRF_CONSTANT = 60;
    private static final double POPULARITY = 0.9;

    private EsciReplay() {
    }

    /**
     * @param products      the catalogue at the start: this many rows from the top of the file
     * @param asideFrom     from this row on, products are set aside for inserts and text changes
     * @param cachedEntries room in the cache, so that entries are evicted too
     */
    record Settings(int products, int asideFrom, int reads, int changes, int changesPerEpoch, int cachedEntries, long seed) {
    }

    record Start(List<ShopProduct> products, int[] rows, List<Query> queries, long[] ids) {
    }

    /** @param shortTextLists filtered text lists with fewer than 100 matches; the same for {@code shortVectorLists} */
    record Facts(int products, int withoutBrand, int queries, int queriesWithMatch, int queriesWithMatchThatPasses, int filteredQueries,
                 int shortTextLists, int shortVectorLists, int mostWords, String longestQuery) {
    }

    record Result(int reads, long hits, long misses, int changes, long epochs, long deleted, long evicted, long outdated,
                  List<String> differences, long scoresChecked, int mostWordsScored, double indexSeconds, double replaySeconds) {
        Result withoutTimes() {
            return new Result(reads, hits, misses, changes, epochs, deleted, evicted, outdated, differences, scoresChecked,
                    mostWordsScored, 0, 0);
        }
    }

    /** The catalogue at the start, and the queries with their simulated filters. The same settings give the same start. */
    static Start start(EsciData data, Settings s) {
        SplittableRandom random = new SplittableRandom(s.seed());
        // IDs in random order: products set aside must not always lose a tie of scores (as in D9).
        long[] ids = new long[data.products()];
        for (int i = 0; i < ids.length; i++) {
            int j = random.nextInt(i + 1);
            ids[i] = ids[j];
            ids[j] = i + 1;
        }
        List<ShopProduct> products = new ArrayList<>();
        int[] rows = new int[s.products()];
        Set<Integer> brands = new HashSet<>();
        for (int row = 0; row < s.products(); row++) {
            rows[row] = row;
            products.add(data.product(row, ids[row], price(random)));
            brands.add(data.brand(row));
        }
        long[] sorted = products.stream().mapToLong(ShopProduct::priceCents).sorted().toArray();
        List<Query> queries = new ArrayList<>();
        for (int q = 0; q < data.queries(); q++) {
            boolean byBrand = random.nextDouble() < 0.5;
            boolean byPrice = random.nextDouble() < 0.3;
            double width = 0.1 + 0.4 * random.nextDouble();
            double from = random.nextDouble() * (1 - width);
            int brand = data.queryBrand(q);
            int category = byBrand && brand != ShopProduct.NO_BRAND && brands.contains(brand) ? brand : Filter.ANY_CATEGORY;
            long lo = Filter.ANY.minPriceCents();
            long hi = Filter.ANY.maxPriceCents();
            if (byPrice) { // a band of the prices, with 10% to 50% of the products (D9)
                lo = sorted[(int) (from * sorted.length)];
                hi = sorted[Math.min(sorted.length - 1, (int) Math.ceil((from + width) * sorted.length) - 1)];
            }
            Filter filter = new Filter(category, lo, hi);
            queries.add(new Query(data.queryText(q) + " " + filter, data.queryTerms(q), data.queryVector(q), filter));
        }
        return new Start(products, rows, queries, ids);
    }

    /** D9: median 20.00, log-sigma 1. */
    private static long price(SplittableRandom random) {
        return clip(Math.exp(Math.log(2_000) + random.nextGaussian()));
    }

    private static long clip(double cents) {
        return Math.clamp(Math.round(cents), 100, 1_000_000);
    }

    static Facts facts(EsciData data, Settings s, Directory index) throws IOException {
        Start start = start(data, s);
        int withMatch = 0;
        int withMatchThatPasses = 0;
        int filtered = 0;
        int shortText = 0;
        int shortVector = 0;
        int longest = 0;
        try (LuceneCatalog catalog = new LuceneCatalog(index, new TextAnalysis())) {
            fill(catalog, start);
            for (int q = 0; q < start.queries().size(); q++) {
                Query query = start.queries().get(q);
                Query unfiltered = new Query(query.key(), query.terms(), query.vector(), Filter.ANY);
                int text = catalog.search(query, ListKind.TEXT, DEPTH_L).size();
                withMatch += catalog.search(unfiltered, ListKind.TEXT, 1).size();
                withMatchThatPasses += text > 0 ? 1 : 0;
                if (!query.filter().equals(Filter.ANY)) {
                    filtered++;
                    shortText += text < DEPTH_L ? 1 : 0;
                    shortVector += catalog.search(query, ListKind.VECTOR, DEPTH_L).size() < DEPTH_L ? 1 : 0;
                }
                if (query.terms().size() > start.queries().get(longest).terms().size()) {
                    longest = q;
                }
            }
        }
        int withoutBrand = (int) start.products().stream().filter(p -> p.category() == ShopProduct.NO_BRAND).count();
        return new Facts(s.products(), withoutBrand, start.queries().size(), withMatch, withMatchThatPasses, filtered, shortText,
                shortVector, start.queries().get(longest).terms().size(), data.queryText(longest));
    }

    private static long fill(LuceneCatalog catalog, Start start) {
        long seq = 0;
        for (ShopProduct p : start.products()) {
            catalog.upsert(++seq, p);
        }
        catalog.startEpoch();
        return seq;
    }

    static Result run(EsciData data, Settings s, Directory index) throws IOException {
        TextAnalysis analysis = new TextAnalysis();
        Start start = start(data, s);
        SplittableRandom random = new SplittableRandom(s.seed() + 1_000_000);
        double[] popularity = new double[start.queries().size()];
        for (int i = 0; i < popularity.length; i++) {
            popularity[i] = (i == 0 ? 0 : popularity[i - 1]) + Math.pow(i + 1, -POPULARITY);
        }
        long time = System.nanoTime();
        try (LuceneCatalog catalog = new LuceneCatalog(index, analysis, s.changesPerEpoch())) {
            Changes changes = new Changes(data, start, s, random.split());
            long seq = fill(catalog, start);
            double indexSeconds = seconds(time);
            time = System.nanoTime();
            CheckedScoring scoring = new CheckedScoring(catalog);
            Map<SmallEntryCache.Removal, Long> removed = new HashMap<>();
            SmallEntryCache cache = new SmallEntryCache(new CacheConfig(TOP_K, DEPTH_L, 0, RRF_CONSTANT, RefillPolicy.LAZY), catalog,
                    scoring, s.cachedEntries(), entry -> 1, (key, why) -> removed.merge(why, 1L, Long::sum));
            List<String> differences = new ArrayList<>();
            int changed = 0;
            for (int read = 0; read < s.reads(); read++) {
                while (changed < s.changes() && (long) changed * s.reads() <= (long) read * s.changes()) { // spread evenly
                    ShopProduct before = changes.next();
                    ShopProduct after = changes.after;
                    seq++;
                    Change change;
                    if (after == null) {
                        catalog.delete(seq, before.id());
                        change = new Change.Delete(seq, before.id());
                    } else {
                        catalog.upsert(seq, after);
                        change = new Change.Upsert(seq, after.analyzed(analysis));
                    }
                    cache.apply(change, before == null ? null : before.analyzed(analysis));
                    changed++;
                }
                int found = Arrays.binarySearch(popularity, random.nextDouble() * popularity[popularity.length - 1]);
                Query query = start.queries().get(Math.min(found >= 0 ? found : -found - 1, popularity.length - 1));
                List<ScoredId> text = catalog.search(query, ListKind.TEXT, DEPTH_L);
                for (ScoredId hit : text) {
                    scoring.requireSame(query, changes.live(hit.productId()).analyzed(analysis), hit.score());
                }
                List<Long> fresh = Rrf.fuse(ids(text), ids(catalog.search(query, ListKind.VECTOR, DEPTH_L)), DEPTH_L, TOP_K, RRF_CONSTANT);
                List<Long> answer = cache.get(query);
                if (!answer.equals(fresh)) {
                    differences.add("read " + read + ", query " + query.key() + ": cache " + answer + ", fresh search " + fresh);
                }
            }
            return new Result(s.reads(), cache.stats().hits(), cache.stats().misses(), changed, catalog.epoch(),
                    removed.getOrDefault(SmallEntryCache.Removal.CHANGED, 0L), removed.getOrDefault(SmallEntryCache.Removal.EVICTED, 0L),
                    removed.getOrDefault(SmallEntryCache.Removal.OUTDATED, 0L), differences, scoring.checked, scoring.mostWords,
                    indexSeconds, seconds(time));
        }
    }

    private static double seconds(long since) {
        return (System.nanoTime() - since) / 1e9;
    }

    private static List<Long> ids(List<ScoredId> list) {
        return list.stream().map(ScoredId::productId).toList();
    }

    /** The scoring of the cache. It also checks for every text score that the sum of the word scores is exact. */
    static final class CheckedScoring implements Scoring {
        private final LuceneCatalog catalog;
        private long checked = 0;
        private int mostWords = 0;

        CheckedScoring(LuceneCatalog catalog) {
            this.catalog = catalog;
        }

        @Override
        public OptionalDouble score(ListKind kind, Query query, Product product) {
            LuceneScoring scoring = catalog.currentScoring();
            OptionalDouble score = scoring.score(kind, query, product);
            if (kind == ListKind.TEXT && score.isPresent()) {
                long length = LuceneScoring.storedLength(product);
                float[] words = new float[query.terms().size()];
                int n = 0;
                for (String term : query.terms()) {
                    Integer count = product.termCounts().get(term);
                    if (count != null) {
                        words[n++] = scoring.termScore(term, count, length);
                    }
                }
                requireExact(Arrays.copyOf(words, n), query.key());
                checked++;
                mostWords = Math.max(mostWords, n);
            }
            return score;
        }

        /** The score that Lucene's search returned must be the one that the cache computes, in every bit. */
        void requireSame(Query query, Product product, double fromSearch) {
            double own = score(ListKind.TEXT, query, product).orElse(Double.NaN);
            if (Double.compare(own, fromSearch) != 0) {
                throw new IllegalStateException("product " + product.id() + ", query " + query.key() + ": " + own + " and " + fromSearch);
            }
        }
    }

    static void requireExact(float[] words, String query) {
        double sum = 0;
        BigDecimal exact = BigDecimal.ZERO;
        for (float word : words) {
            sum += word;
            exact = exact.add(new BigDecimal(word));
        }
        if (exact.compareTo(new BigDecimal(sum)) != 0) {
            throw new IllegalStateException("the sum of the word scores is not exact: " + Arrays.toString(words) + ", query " + query);
        }
    }

    /** Simulated changes with the shares BALANCED of D9. New texts, vectors and brands come from products set aside. */
    private static final class Changes {
        private final EsciData data;
        private final SplittableRandom random;
        private final long[] ids;
        private final List<Long> liveIds = new ArrayList<>();
        private final Map<Long, long[]> live = new HashMap<>(); // ID to row and price
        private int nextAside;
        private ShopProduct after;

        Changes(EsciData data, Start start, Settings s, SplittableRandom random) {
            this.data = data;
            this.random = random;
            this.ids = start.ids();
            this.nextAside = s.asideFrom();
            for (int row : start.rows()) {
                ShopProduct p = start.products().get(row);
                liveIds.add(p.id());
                live.put(p.id(), new long[] {row, p.priceCents()});
            }
        }

        ShopProduct live(long id) {
            long[] rowAndPrice = live.get(id);
            return data.product((int) rowAndPrice[0], id, rowAndPrice[1]);
        }

        /** Returns the old version, or null for an insert. The new version is then in {@link #after}, null for a deletion. */
        ShopProduct next() {
            int w = random.nextInt(100);
            if (w < 25 || liveIds.isEmpty()) {
                int row = nextAside++;
                liveIds.add(ids[row]);
                live.put(ids[row], new long[] {row, price(random)});
                after = live(ids[row]);
                return null;
            }
            int place = random.nextInt(liveIds.size());
            long id = liveIds.get(place);
            ShopProduct before = live(id);
            if (w < 50) {
                liveIds.set(place, liveIds.getLast());
                liveIds.removeLast();
                live.remove(id);
                after = null;
                return before;
            }
            long[] rowAndPrice = live.get(id);
            if (w < 90) {
                rowAndPrice[1] = clip(rowAndPrice[1] * Math.exp(0.15 * random.nextGaussian()));
            } else {
                rowAndPrice[0] = nextAside++;
            }
            after = live(id);
            return before;
        }
    }

    /**
     * Usage: EsciReplay facts|run DATA PRODUCTS READS CHANGES OUT [memory]. The index is written to a new folder in DATA,
     * or kept in memory. Memory is faster with many changes on Windows, where opening files is slow.
     */
    public static void main(String[] args) throws IOException {
        Path dataDir = Path.of(args[1]);
        Settings s = new Settings(Integer.parseInt(args[2]), 100_000, Integer.parseInt(args[3]), Integer.parseInt(args[4]), 1_000, 2_500, 402);
        String version = SmallCatalogueDrift.version();
        EsciData data = EsciData.load(dataDir, new TextAnalysis());
        Directory index = args.length > 6 && args[6].equals("memory") ? new ByteBuffersDirectory()
                : FSDirectory.open(Files.createTempDirectory(dataDir, "index-" + s.products() + "-"));
        String text;
        boolean ok = true;
        if (args[0].equals("facts")) {
            text = facts(data, s, index).toString();
        } else {
            Result r = run(data, s, index);
            ok = r.differences().isEmpty();
            text = "differences: " + r.differences().size() + "\n" + r;
        }
        String out = "Real ESCI products and queries. Prices, filters, popularity and changes are simulated.\nVersion " + version + ", " + s
                + "\n" + text + "\n";
        Files.writeString(Path.of(args[5]), out);
        System.out.print(out);
        if (!ok) {
            System.exit(1);
        }
    }
}
