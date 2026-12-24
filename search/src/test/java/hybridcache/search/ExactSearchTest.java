package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.InMemoryCatalog;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.LongStream;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The first L results of Lucene must be the first L of a full sort of all products by score, then product ID. The hard
 * part is a tie at the last place: there the lower product ID must win, wherever it lies in the index.
 */
class ExactSearchTest {
    static final int L = 100;
    static final float[] EAST = {1, 0};
    static final float[] NORTH = {0, 1};

    private final TextAnalysis analysis = new TextAnalysis();
    private final Map<String, Integer> counted = new TreeMap<>();

    /**
     * 95 products are better, 50 share the next score. So places 96 to 100 go to the 5 lowest IDs of the 50. The expected
     * IDs are written down here, not computed by other code. Products enter in random order, in several segments.
     */
    @ParameterizedTest
    @EnumSource(ListKind.class)
    void tieAtPlace100GoesToTheLowestIds(ListKind kind) throws IOException {
        for (long seed = 1; seed <= 20; seed++) {
            Random random = new Random(seed);
            // Tied: 1001 to 1050. Better: 2001 to 2095, so a high ID alone never decides. Worse: 1 to 60.
            List<ShopProduct> products = new ArrayList<>();
            LongStream.rangeClosed(1001, 1050).forEach(id -> products.add(product(id, "mug red", EAST, 5, 1)));
            LongStream.rangeClosed(2001, 2095).forEach(id -> products.add(product(id, "mug mug", new float[] {0.6f, 0.8f}, 5, 1)));
            LongStream.rangeClosed(1, 60).forEach(id -> products.add(product(id, "mug red tall cup", new float[] {0.8f, -0.6f}, 5, 1)));
            Collections.shuffle(products, random);
            try (LuceneCatalog catalog = catalog()) {
                long seq = 0;
                for (ShopProduct p : products) {
                    catalog.upsert(++seq, p);
                    if (seq % 50 == 0) {
                        catalog.currentReader(); // closes a segment
                    }
                }
                assertTrue(catalog.currentReader().leaves().size() > 1, "one segment would be too easy");
                catalog.startEpoch();
                Query query = query("mug", new float[] {0.6f, 0.8f}, Filter.ANY);

                List<Long> best = new ArrayList<>(LongStream.rangeClosed(2001, 2095).boxed().toList());
                best.addAll(List.of(1001L, 1002L, 1003L, 1004L, 1005L));
                assertEquals(best, ids(catalog.search(query, kind, L)), "seed=" + seed);

                // A rewritten product moves to the end of the index. Its place in the ranking must not change.
                catalog.upsert(++seq, product(1001, "mug red", EAST, 6, 2));
                assertEquals(best, ids(catalog.search(query, kind, L)), "after an update, seed=" + seed);

                // Without 1003, the next of the tied products moves up.
                catalog.delete(++seq, 1003);
                best.remove(1003L);
                best.add(1006L);
                assertEquals(best, ids(catalog.search(query, kind, L)), "after a delete, seed=" + seed);
            }
        }
    }

    /** Prices and categories at, below and above each limit, against IDs written down by hand. */
    @ParameterizedTest
    @EnumSource(ListKind.class)
    void filterLimitsAreInclusive(ListKind kind) {
        try (LuceneCatalog catalog = catalog()) {
            long seq = 0;
            catalog.upsert(++seq, product(1, "mug", EAST, 99, 1));
            catalog.upsert(++seq, product(2, "mug", EAST, 100, 1));
            catalog.upsert(++seq, product(3, "mug", EAST, 200, 2));
            catalog.upsert(++seq, product(4, "mug", EAST, 201, 2));
            catalog.upsert(++seq, product(5, "mug", EAST, 150, ShopProduct.NO_BRAND));
            catalog.upsert(++seq, product(6, "mug", EAST, Long.MAX_VALUE, 3));
            catalog.startEpoch();
            Map<Filter, List<Long>> expected = Map.of(
                    Filter.ANY, List.of(1L, 2L, 3L, 4L, 5L, 6L),
                    price(100, 200), List.of(2L, 3L, 5L),
                    price(Long.MIN_VALUE, 99), List.of(1L),
                    price(201, Long.MAX_VALUE), List.of(4L, 6L),
                    price(200, 100), List.of(),
                    price(300, 400), List.of(),
                    new Filter(1, Long.MIN_VALUE, Long.MAX_VALUE), List.of(1L, 2L),
                    new Filter(2, 0, 200), List.of(3L),
                    new Filter(9, Long.MIN_VALUE, Long.MAX_VALUE), List.of());
            expected.forEach((filter, ids) ->
                    assertEquals(ids, ids(catalog.search(query("mug", EAST, filter), kind, L)), filter.toString()));

            catalog.upsert(++seq, product(2, "mug", EAST, 99, 1)); // only the price changes
            assertEquals(List.of(3L, 5L), ids(catalog.search(query("mug", EAST, price(100, 200)), kind, L)));
        }
    }

    /** A filter alone is no match: the text list needs at least one word of the query. */
    @Test
    void textListNeedsAWordEvenWithAFilter() {
        try (LuceneCatalog catalog = catalog()) {
            catalog.startEpoch();
            for (ListKind kind : ListKind.values()) {
                assertEquals(List.of(), catalog.search(query("mug", EAST, Filter.ANY), kind, L), "empty catalogue");
            }
            catalog.upsert(1, product(1, "mug", EAST, 5, 1));
            catalog.upsert(2, product(2, "red cup", NORTH, 5, 1));
            catalog.upsert(3, product(3, "", NORTH, 5, 1));
            assertEquals(List.of(1L), ids(catalog.search(query("mug", EAST, price(0, 9)), ListKind.TEXT, L)));
            assertEquals(List.of(), ids(catalog.search(query("...", EAST, price(0, 9)), ListKind.TEXT, L)));
            assertEquals(List.of(1L, 2L, 3L), ids(catalog.search(query("...", EAST, price(0, 9)), ListKind.VECTOR, L)));
        }
    }

    @Test
    void aRepeatedQueryWordCountsOnce() {
        try (LuceneCatalog catalog = catalog()) {
            catalog.upsert(1, product(1, "mug red", EAST, 5, 1));
            catalog.upsert(2, product(2, "tall cup", EAST, 5, 1));
            catalog.startEpoch();
            assertEquals(catalog.search(query("mug red", EAST, Filter.ANY), ListKind.TEXT, L),
                    catalog.search(query("mug Mug red MUG", EAST, Filter.ANY), ListKind.TEXT, L));
        }
    }

    /**
     * Few words and few vectors, so ties are everywhere. After each batch of changes, every search is compared with a full
     * sort of all live products (class InMemoryCatalog of module core, which knows nothing about the index).
     */
    @ParameterizedTest
    @ValueSource(longs = {21, 22, 23, 24, 25, 26})
    void randomSearchesEqualAFullSort(long seed) throws IOException {
        Random random = new Random(seed);
        List<float[]> vectors = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            double angle = random.nextInt(360) * Math.PI / 180;
            vectors.add(new float[] {(float) Math.cos(angle), (float) Math.sin(angle)});
        }
        try (LuceneCatalog catalog = catalog()) {
            long seq = 0;
            InMemoryCatalog all = null;
            List<ShopProduct> start = new ArrayList<>();
            for (long id = 1; id <= 900; id++) {
                start.add(randomProduct(random, id * 7 % 901, vectors)); // IDs in mixed order
            }
            for (ShopProduct p : start) {
                catalog.upsert(++seq, p);
            }
            for (int round = 0; round < 40; round++) {
                if (round % 15 == 0) {
                    // A new epoch changes all scores, so the full sort starts again with the live products.
                    LuceneScoring scoring = new LuceneScoring(catalog.startEpoch());
                    InMemoryCatalog next = new InMemoryCatalog(scoring);
                    long n = 0;
                    if (all == null) {
                        for (ShopProduct p : start) {
                            next.apply(new Change.Upsert(++n, p.analyzed(analysis)));
                        }
                    } else {
                        for (var p : all.liveProducts()) {
                            next.apply(new Change.Upsert(++n, p));
                        }
                    }
                    all = next;
                }
                for (int i = 0; i < 25; i++) {
                    long id = 1 + random.nextInt(1_000);
                    if (random.nextInt(4) == 0) {
                        catalog.delete(++seq, id);
                        all.apply(new Change.Delete(1_000_000 + seq, id));
                    } else {
                        ShopProduct p = randomProduct(random, id, vectors);
                        catalog.upsert(++seq, p);
                        all.apply(new Change.Upsert(1_000_000 + seq, p.analyzed(analysis)));
                    }
                }
                if (round % 9 == 8) {
                    catalog.writer.forceMerge(1);
                }
                for (int q = 0; q < 40; q++) {
                    Query query = query(randomText(random, 3), vectors.get(random.nextInt(vectors.size())), randomFilter(random));
                    for (ListKind kind : ListKind.values()) {
                        List<ScoredId> sorted = all.search(query, kind, Integer.MAX_VALUE);
                        for (int limit : new int[] {L, 1 + random.nextInt(150)}) {
                            List<ScoredId> expected = sorted.subList(0, Math.min(limit, sorted.size()));
                            assertEquals(expected, catalog.search(query, kind, limit),
                                    () -> "seed=" + seed + " " + kind + " limit " + limit + " " + query);
                            count(kind, query.filter(), sorted, limit);
                        }
                    }
                }
            }
            assertTrue(catalog.currentReader().numDeletedDocs() > 0, "deleted copies must be in the index");
        }
        System.out.println("seed " + seed + ", every list equals the full sort:");
        counted.forEach((what, n) -> System.out.printf("  %-48s %,7d%n", what, n));
        for (ListKind kind : ListKind.values()) {
            assertTrue(counted.getOrDefault(kind + ", tie across place 100", 0) >= 100, "too few ties at place 100");
            assertTrue(counted.getOrDefault(kind + ", tie across place 100 and a filter", 0) >= 30, "too few of both");
            assertTrue(counted.getOrDefault(kind + ", with a filter", 0) >= 100, "too few filters");
            assertTrue(counted.getOrDefault(kind + ", empty", 0) >= 5, "too few empty lists");
        }
    }

    private void count(ListKind kind, Filter filter, List<ScoredId> sorted, int limit) {
        counted.merge(kind + ", all lists", 1, Integer::sum);
        if (!filter.equals(Filter.ANY)) {
            counted.merge(kind + ", with a filter", 1, Integer::sum);
        }
        if (sorted.isEmpty()) {
            counted.merge(kind + ", empty", 1, Integer::sum);
        } else if (sorted.size() < limit) {
            counted.merge(kind + ", fewer matches than places", 1, Integer::sum);
        }
        if (sorted.size() > limit && sorted.get(limit - 1).score() == sorted.get(limit).score()) {
            counted.merge(kind + (limit == L ? ", tie across place 100" : ", tie across another last place"), 1, Integer::sum);
            if (limit == L && !filter.equals(Filter.ANY)) {
                counted.merge(kind + ", tie across place 100 and a filter", 1, Integer::sum);
            }
        }
    }

    private LuceneCatalog catalog() {
        return new LuceneCatalog(new ByteBuffersDirectory(), analysis);
    }

    private Query query(String text, float[] vector, Filter filter) {
        return new Query(text, analysis.queryTerms(text), vector, filter);
    }

    private static ShopProduct product(long id, String text, float[] vector, long price, int category) {
        return new ShopProduct(id, text, vector, price, category);
    }

    private static Filter price(long min, long max) {
        return new Filter(Filter.ANY_CATEGORY, min, max);
    }

    private static List<Long> ids(List<ScoredId> list) {
        List<Long> ids = list.stream().map(ScoredId::productId).toList();
        Set<Long> different = new HashSet<>(ids);
        assertEquals(different.size(), ids.size(), "a product appears twice");
        return ids;
    }

    private static ShopProduct randomProduct(Random random, long id, List<float[]> vectors) {
        return new ShopProduct(id, randomText(random, 4), vectors.get(random.nextInt(vectors.size())),
                random.nextInt(20), random.nextInt(5));
    }

    private static String randomText(Random random, int maxWords) {
        StringBuilder text = new StringBuilder();
        for (int i = 1 + random.nextInt(maxWords); i > 0; i--) {
            text.append("w").append((int) Math.pow(30, random.nextDouble())).append(' ');
        }
        return text.toString();
    }

    private static Filter randomFilter(Random random) {
        long min = random.nextInt(22);
        long max = random.nextInt(12) == 0 ? min - 1 : min + random.nextInt(12);
        return switch (random.nextInt(4)) {
            case 0 -> Filter.ANY;
            case 1 -> new Filter(1 + random.nextInt(5), Long.MIN_VALUE, Long.MAX_VALUE); // 5 exists nowhere
            case 2 -> price(min, max);
            default -> new Filter(1 + random.nextInt(4), min, max);
        };
    }
}
