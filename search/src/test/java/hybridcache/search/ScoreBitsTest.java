package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The cache scores one product without a search. That score must equal the score of a Lucene search in every bit, for
 * live products and for the old versions of changed and deleted products. Without this, no cached list can be trusted.
 */
class ScoreBitsTest {
    static final int PRODUCTS = 300;
    static final int ROUNDS = 25;
    static final int CHANGES_PER_ROUND = 30;
    static final int QUERIES_PER_ROUND = 12;
    static final int DIMENSIONS = 384;
    static final int EVERYTHING = 100_000;

    private final TextAnalysis analysis = new TextAnalysis();
    private final Map<String, Long> compared = new TreeMap<>();
    /** Changes when an epoch starts, so that later texts contain words that the frozen statistics do not know. */
    private String newWord = "fresh0x";

    /**
     * Each round: search, change products, search again. The old version of a changed product must get the score that
     * Lucene gave it before the change, the new version the score that Lucene gives it now.
     */
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6})
    void cacheScoresEqualLuceneScoresBitForBit(long seed) throws IOException {
        Random random = new Random(seed);
        TreeMap<Long, ShopProduct> live = new TreeMap<>();
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
            long seq = 0;
            for (long id = 1; id <= PRODUCTS; id++) {
                live.put(id, randomProduct(random, id));
                catalog.upsert(++seq, live.get(id));
            }
            long nextId = PRODUCTS + 1;
            LuceneScoring scoring = null;
            for (int round = 0; round < ROUNDS; round++) {
                if (round % 10 == 0) { // three epochs, the later ones start with deleted products in the index
                    scoring = new LuceneScoring(catalog.startEpoch());
                    newWord = "fresh" + (round / 10 + 1) + "x";
                }
                List<Query> queries = randomQueries(random);
                List<Map<ListKind, Map<Long, Double>>> before = searchAll(catalog, queries);

                Map<Long, ShopProduct> old = new HashMap<>();
                Set<Long> added = new HashSet<>();
                while (old.size() + added.size() < CHANGES_PER_ROUND) {
                    int what = random.nextInt(10);
                    if (what < 2) {
                        ShopProduct p = randomProduct(random, nextId++);
                        live.put(p.id(), p);
                        added.add(p.id());
                        catalog.upsert(++seq, p);
                        continue;
                    }
                    ShopProduct p = new ArrayList<>(live.values()).get(random.nextInt(live.size()));
                    if (old.containsKey(p.id()) || added.contains(p.id())) {
                        continue;
                    }
                    old.put(p.id(), p);
                    if (what < 4) {
                        live.remove(p.id());
                        catalog.delete(++seq, p.id());
                    } else {
                        live.put(p.id(), changed(random, p, what));
                        catalog.upsert(++seq, live.get(p.id()));
                    }
                }
                if (round % 7 == 6) {
                    catalog.writer.forceMerge(1);
                }

                List<Map<ListKind, Map<Long, Double>>> after = searchAll(catalog, queries);
                String where = "seed=" + seed + " round=" + round;
                for (int q = 0; q < queries.size(); q++) {
                    for (ListKind kind : ListKind.values()) {
                        for (ShopProduct p : old.values()) {
                            String group = live.containsKey(p.id()) ? "old version of a changed product" : "deleted product";
                            check(where, group, kind, queries.get(q), p, scoring, before.get(q).get(kind));
                        }
                        for (ShopProduct p : live.values()) {
                            check(where, "live product", kind, queries.get(q), p, scoring, after.get(q).get(kind));
                        }
                        assertTrue(live.keySet().containsAll(after.get(q).get(kind).keySet()), where + ": dead product found");
                    }
                }
            }
        }
        System.out.println("seed " + seed + ", every score equal in every bit:");
        compared.forEach((group, n) -> System.out.printf("  %-52s %,9d%n", group, n));
        assertEquals(12, compared.size(), "3 groups of products, each with: text, text with a new word, no match, vector");
    }

    /** Lengths around every rounding step, high counts, and terms that are rare, common or new. */
    @Test
    void longTextsAndExtremeCounts() {
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
            List<ShopProduct> products = new ArrayList<>();
            float[] vector = unit(new Random(1));
            for (int length = 1; length <= 20_000; length = length < 300 ? length + 1 : length * 21 / 20) {
                int mugs = Math.max(1, length / (1 + products.size() % 9));
                products.add(new ShopProduct(products.size() + 1, "mug ".repeat(mugs) + "filler ".repeat(length - mugs),
                        vector, 1, 0));
            }
            for (int i = 0; i < products.size(); i += 2) {
                catalog.upsert(i + 1, products.get(i));
            }
            LuceneScoring scoring = new LuceneScoring(catalog.startEpoch());
            long seq = products.size();
            for (int i = 1; i < products.size(); i += 2) {
                catalog.upsert(++seq, products.get(i));
            }
            catalog.upsert(++seq, new ShopProduct(5_000, "mug brandnew brandnew", vector, 1, 0));
            products.add(new ShopProduct(5_000, "mug brandnew brandnew", vector, 1, 0));
            for (String text : List.of("mug", "filler", "mug filler", "brandnew", "mug brandnew nowhere")) {
                Query query = new Query(text, analysis.queryTerms(text), vector, Filter.ANY);
                Map<Long, Double> found = scores(catalog.search(query, ListKind.TEXT, EVERYTHING));
                for (ShopProduct p : products) {
                    check("long texts", "long text", ListKind.TEXT, query, p, scoring, found);
                }
            }
        }
        System.out.println("texts of 1 to 20,000 words, every score equal in every bit: " + compared);
    }

    /** Outside check: search and cache share Lucene's scoring, so a shared mistake would stay hidden without this. */
    @ParameterizedTest
    @ValueSource(longs = {11, 12, 13})
    void sameAsPlainLuceneAndAsAnIndependentFormula(long seed) throws IOException {
        Random random = new Random(seed);
        TreeMap<Long, ShopProduct> live = new TreeMap<>();
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
            long seq = 0;
            for (long id = 1; id <= PRODUCTS; id++) {
                live.put(id, randomProduct(random, id));
                catalog.upsert(++seq, live.get(id));
            }
            catalog.currentReader(); // writes the segment, so the deletions below leave dead copies in it
            for (long id = 1; id <= PRODUCTS; id += 10) {
                live.remove(id);
                catalog.delete(++seq, id);
            }
            assertEquals(PRODUCTS / 10, catalog.currentReader().numDeletedDocs(), "dead copies that the statistics must ignore");
            catalog.startEpoch();
            List<Query> queries = randomQueries(random);
            List<List<ScoredId>> ours = new ArrayList<>();
            int matches = 0;
            for (Query query : queries) {
                List<ScoredId> found = catalog.search(query, ListKind.TEXT, EVERYTHING);
                ours.add(found);
                matches += found.size();
                Map<Long, Double> expected = formula(query, live.values());
                assertEquals(expected.keySet(), scores(found).keySet(), "seed=" + seed);
                for (ScoredId hit : found) {
                    double e = expected.get(hit.productId());
                    assertEquals(e, hit.score(), 1e-5 * e, "seed=" + seed + " product " + hit.productId());
                }
            }
            assertTrue(matches > 500, "too few matches to mean anything: " + matches);

            catalog.writer.forceMerge(1); // now Lucene's own statistics contain no deleted product
            DirectoryReader reader = catalog.currentReader();
            IndexSearcher plain = new IndexSearcher(reader);
            for (int q = 0; q < queries.size(); q++) {
                if (ours.get(q).isEmpty()) {
                    continue;
                }
                List<Integer> bits = new ArrayList<>();
                for (var hit : plain.search(LuceneCatalog.textQuery(queries.get(q)), EVERYTHING).scoreDocs) {
                    bits.add(Float.floatToRawIntBits(hit.score));
                }
                assertEquals(ours.get(q).stream().map(s -> Float.floatToRawIntBits((float) s.score())).toList(), bits,
                        "seed=" + seed);
            }
            System.out.println("seed " + seed + ": " + matches + " matches agree with plain Lucene and with the formula");
        }
    }

    private void check(String where, String group, ListKind kind, Query query, ShopProduct shopProduct,
            LuceneScoring scoring, Map<Long, Double> lucene) {
        // From the raw text again, as a later process that reads the old version from the shop would do.
        Product product = shopProduct.analyzed(analysis);
        OptionalDouble cache = scoring.score(kind, query, product);
        Double expected = lucene.get(product.id());
        String message = where + ", " + group + " " + product.id() + ", " + kind + ", query " + query.terms();
        assertEquals(expected != null, cache.isPresent(), message + ": match");
        if (expected != null) {
            assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(cache.getAsDouble()),
                    () -> message + ": Lucene " + expected + ", cache " + cache.getAsDouble());
            if (kind == ListKind.TEXT) {
                checkSumIsExact(message, query, product, scoring);
            }
        }
        boolean isNew = query.terms().stream().anyMatch(t -> t.startsWith(newWord) && product.termCounts().containsKey(t));
        String result = kind == ListKind.VECTOR ? "vector" : expected == null ? "text, no match"
                : isNew ? "text, word new in this epoch" : "text";
        compared.merge(group + ", " + result, 1L, Long::sum);
    }

    /** Lucene may add the terms in any order. That is safe only if adding them in double loses nothing. */
    private void checkSumIsExact(String message, Query query, Product product, LuceneScoring scoring) {
        double sum = 0;
        BigDecimal exact = BigDecimal.ZERO;
        for (String term : query.terms()) {
            Integer count = product.termCounts().get(term);
            if (count != null) {
                float score = scoring.termScore(term, count, LuceneScoring.storedLength(product));
                sum += score;
                exact = exact.add(new BigDecimal(score));
            }
        }
        assertEquals(0, exact.compareTo(new BigDecimal(sum)), message + ": sum of the terms is not exact");
    }

    private static List<Map<ListKind, Map<Long, Double>>> searchAll(LuceneCatalog catalog, List<Query> queries) {
        List<Map<ListKind, Map<Long, Double>>> results = new ArrayList<>();
        for (Query query : queries) {
            Map<ListKind, Map<Long, Double>> both = new HashMap<>();
            for (ListKind kind : ListKind.values()) {
                List<ScoredId> found = catalog.search(query, kind, EVERYTHING);
                assertEquals(found.stream().sorted(ScoredId.RANK_ORDER).toList(), found, "order");
                both.put(kind, scores(found));
            }
            results.add(both);
        }
        return results;
    }

    private static Map<Long, Double> scores(List<ScoredId> list) {
        Map<Long, Double> scores = new HashMap<>();
        for (ScoredId hit : list) {
            assertEquals(null, scores.put(hit.productId(), hit.score()), "product found twice: " + hit.productId());
        }
        return scores;
    }

    /** BM25 written from its definition, with its own counts. Only the rounding of the length is Lucene's. */
    private Map<Long, Double> formula(Query query, Iterable<ShopProduct> live) {
        Map<Long, Map<String, Integer>> texts = new HashMap<>();
        Map<String, Integer> productsWith = new HashMap<>();
        double words = 0;
        int n = 0;
        for (ShopProduct p : live) {
            Map<String, Integer> counts = analysis.termCounts(p.text());
            texts.put(p.id(), counts);
            counts.keySet().forEach(t -> productsWith.merge(t, 1, Integer::sum));
            words += length(counts);
            n += counts.isEmpty() ? 0 : 1;
        }
        Map<Long, Double> scores = new HashMap<>();
        for (var text : texts.entrySet()) {
            double length = org.apache.lucene.util.SmallFloat.byte4ToInt(
                    org.apache.lucene.util.SmallFloat.intToByte4(length(text.getValue())));
            for (String term : query.terms()) {
                double tf = text.getValue().getOrDefault(term, 0);
                if (tf > 0) {
                    double df = productsWith.get(term);
                    double idf = Math.log(1 + (n - df + 0.5) / (df + 0.5));
                    scores.merge(text.getKey(), idf * tf / (tf + 1.2 * (0.25 + 0.75 * length / (words / n))), Double::sum);
                }
            }
        }
        return scores;
    }

    private static int length(Map<String, Integer> counts) {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    // Random texts: a few very common words, many rare ones, capitals, punctuation, accents, and some very long texts.

    private ShopProduct randomProduct(Random random, long id) {
        return new ShopProduct(id, randomText(random), unit(random), random.nextInt(10_000), random.nextInt(5));
    }

    private ShopProduct changed(Random random, ShopProduct p, int what) {
        return switch (what) {
            case 4 -> new ShopProduct(p.id(), p.text(), p.vector(), p.priceCents() + 1, p.category());
            case 5 -> new ShopProduct(p.id(), p.text() + " " + word(random), p.vector(), p.priceCents(), p.category());
            default -> randomProduct(random, p.id());
        };
    }

    private String randomText(Random random) {
        int kind = random.nextInt(20);
        int length = kind == 0 ? 0 : kind == 1 ? 200 + random.nextInt(1_500) : 1 + random.nextInt(60);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < length; i++) {
            text.append(word(random)).append(random.nextInt(6) == 0 ? ", " : " ");
        }
        return text.toString();
    }

    private String word(Random random) {
        if (random.nextInt(500) == 0) {
            return "x".repeat(300); // the analyzer cuts words after 255 letters
        }
        if (random.nextInt(25) == 0) {
            return newWord + random.nextInt(4);
        }
        int rank = (int) Math.pow(400, random.nextDouble()); // 1 is by far the most common
        String word = switch (rank % 5) {
            case 0 -> "café" + rank;
            case 1 -> "Mug" + rank;
            case 2 -> "men's" + rank;
            case 3 -> "usb-" + rank;
            default -> "w" + rank;
        };
        return random.nextInt(4) == 0 ? word.toUpperCase(java.util.Locale.ROOT) : word;
    }

    private List<Query> randomQueries(Random random) {
        List<Query> queries = new ArrayList<>();
        for (int q = 0; q < QUERIES_PER_ROUND; q++) {
            StringBuilder text = new StringBuilder();
            for (int i = 1 + random.nextInt(8); i > 0; i--) {
                text.append(random.nextInt(15) == 0 ? "nowhere" : word(random)).append(' ');
            }
            queries.add(new Query(text.toString(), analysis.queryTerms(text.toString()), unit(random), Filter.ANY));
        }
        return queries;
    }

    private static float[] unit(Random random) {
        double[] raw = new double[DIMENSIONS];
        double squares = 0;
        for (int i = 0; i < DIMENSIONS; i++) {
            raw[i] = random.nextGaussian();
            squares += raw[i] * raw[i];
        }
        float[] vector = new float[DIMENSIONS];
        for (int i = 0; i < DIMENSIONS; i++) {
            vector[i] = (float) (raw[i] / Math.sqrt(squares));
        }
        return vector;
    }
}
