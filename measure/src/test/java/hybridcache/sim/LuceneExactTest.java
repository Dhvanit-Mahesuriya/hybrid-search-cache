package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.search.EsciTraffic;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.ShopProduct;
import hybridcache.search.TextAnalysis;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

/**
 * The exact helper of D19 on a small random catalogue: after every change, the kept lists of every query must equal a
 * full Lucene search, every score bit for bit. The catalogue is small, so many lists hold every match (short lists)
 * and products often cross the end of a list; with depth 12 the end of a full list is crossed most often.
 */
class LuceneExactTest {
    private static final int WORDS = 30;
    private static final int DIMENSIONS = 8;
    private static final int BRANDS = 4;

    /** A random shop: products, queries and a stream of changes, all from one seed. */
    static final class Shop {
        final SplittableRandom rnd;
        final Map<Long, ShopProduct> live = new HashMap<>();
        final List<Long> ids = new ArrayList<>();
        final List<Query> queries = new ArrayList<>();
        long nextId = 1;

        Shop(long seed, int products, int queryCount) {
            rnd = new SplittableRandom(seed);
            for (int i = 0; i < products; i++) {
                add(newProduct(nextId++));
            }
            for (int q = 0; q < queryCount; q++) {
                Set<String> terms = new LinkedHashSet<>();
                int length = 1 + rnd.nextInt(3);
                while (terms.size() < length) {
                    terms.add(word());
                }
                int category = rnd.nextInt(3) == 0 ? 1 + rnd.nextInt(BRANDS) : Filter.ANY_CATEGORY;
                long lo = Filter.ANY.minPriceCents();
                long hi = Filter.ANY.maxPriceCents();
                if (rnd.nextInt(3) == 0) {
                    lo = 100 + rnd.nextInt(4_000);
                    hi = lo + 1_000 + rnd.nextInt(5_000);
                }
                Filter filter = new Filter(category, lo, hi);
                queries.add(new Query(String.join(" ", terms) + " " + filter + " #" + q, terms, vector(), filter));
            }
        }

        String word() {
            return "w" + (int) Math.floor(Math.pow(rnd.nextDouble(), 2) * WORDS); // some words are common
        }

        float[] vector() {
            float[] v = new float[DIMENSIONS];
            double sum = 0;
            for (int i = 0; i < v.length; i++) {
                v[i] = (float) rnd.nextGaussian();
                sum += v[i] * v[i];
            }
            float norm = (float) Math.sqrt(sum);
            for (int i = 0; i < v.length; i++) {
                v[i] /= norm;
            }
            return v;
        }

        String text() {
            StringBuilder sb = new StringBuilder();
            int length = 2 + rnd.nextInt(7);
            for (int i = 0; i < length; i++) {
                sb.append(word()).append(' ');
            }
            return sb.toString().trim();
        }

        ShopProduct newProduct(long id) {
            return new ShopProduct(id, text(), vector(), 100 + rnd.nextInt(9_900), rnd.nextInt(BRANDS + 1));
        }

        void add(ShopProduct p) {
            if (live.put(p.id(), p) == null) {
                ids.add(p.id());
            }
        }

        /** Inserts, deletes, price changes, text changes (new words and vector) and brand changes. */
        EsciTraffic.Write nextChange() {
            int w = rnd.nextInt(100);
            if (w < 20 || ids.isEmpty()) {
                ShopProduct p = newProduct(nextId++);
                add(p);
                return new EsciTraffic.Write(p.id(), null, p);
            }
            int place = rnd.nextInt(ids.size());
            long id = ids.get(place);
            ShopProduct old = live.get(id);
            ShopProduct now;
            if (w < 40) {
                ids.set(place, ids.getLast());
                ids.removeLast();
                live.remove(id);
                return new EsciTraffic.Write(id, old, null);
            } else if (w < 75) {
                now = new ShopProduct(id, old.text(), old.vector(), Math.max(100, old.priceCents() + rnd.nextInt(2_001) - 1_000),
                        old.category());
            } else if (w < 92) {
                now = new ShopProduct(id, text(), vector(), old.priceCents(), old.category());
            } else {
                now = new ShopProduct(id, old.text(), old.vector(), old.priceCents(), rnd.nextInt(BRANDS + 1));
            }
            live.put(id, now);
            return new EsciTraffic.Write(id, old, now);
        }
    }

    static LuceneCatalog filled(Shop shop, TextAnalysis analysis) {
        LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, 1_000_000);
        long seq = 0;
        for (long id : shop.ids) {
            catalog.upsert(++seq, shop.live.get(id));
        }
        catalog.startEpoch();
        return catalog;
    }

    @ParameterizedTest
    @CsvSource({"1, 111, 100", "2, 111, 100", "3, 12, 10", "4, 12, 10", "5, 3, 2"})
    void keptListsEqualAFullSearchAfterEveryChange(long seed, int memoDepth, int depthL) {
        TextAnalysis analysis = new TextAnalysis();
        Shop shop = new Shop(seed, 300, 60);
        try (LuceneCatalog catalog = filled(shop, analysis)) {
            LuceneExact exact = new LuceneExact(catalog, analysis, memoDepth, depthL);
            long kept = 0;
            for (int change = 0; change <= 1_500; change++) {
                if (change > 0) {
                    exact.apply(shop.nextChange());
                }
                for (Query q : shop.queries) {
                    exact.freshTopK(q, depthL, Math.min(10, depthL), 60);
                    exact.checkAgainstFullSearch(q); // throws if a kept list differs
                    assertEquals(catalog.search(q, ListKind.TEXT, depthL).size() < depthL
                            || catalog.search(q, ListKind.VECTOR, depthL).size() < depthL, exact.isShort(q));
                }
                kept += shop.queries.size() * 2L;
            }
            // Most lists must have been kept, not searched again, or the test would not test the rule.
            assertTrue(exact.computedSearches() < kept / 2, exact.computedSearches() + " searches for " + kept + " lists");
            assertTrue(exact.computedSearches() > shop.queries.size() * 2L + 100, "the changes altered almost no list");
        }
    }

    @Test
    void aKeptListThatAChangeAlteredIsCaught() {
        TextAnalysis analysis = new TextAnalysis();
        Shop shop = new Shop(7, 300, 60);
        try (LuceneCatalog catalog = filled(shop, analysis)) {
            LuceneExact exact = new LuceneExact(catalog, analysis, 111, 100);
            Query q = shop.queries.getFirst();
            List<ScoredId> vector = exact.search(q, ListKind.VECTOR, 100);
            exact.search(q, ListKind.TEXT, 100);
            long inList = vector.getFirst().productId();
            ShopProduct old = shop.live.get(inList);
            exact.applyLeavingMemoStaleForTest(new EsciTraffic.Write(inList, old, null));
            assertThrows(HelperDifference.class, () -> exact.checkAgainstFullSearch(q));
        }
    }

    /** A stale vector list alone must be caught: the check compares both lists. */
    @Test
    void aStaleVectorListAloneIsCaught() {
        TextAnalysis analysis = new TextAnalysis();
        Shop shop = new Shop(8, 300, 60);
        try (LuceneCatalog catalog = filled(shop, analysis)) {
            LuceneExact exact = new LuceneExact(catalog, analysis, 111, 100);
            for (Query q : shop.queries) {
                List<ScoredId> text = exact.search(q, ListKind.TEXT, 111); // the whole kept lists
                List<ScoredId> vector = exact.search(q, ListKind.VECTOR, 111);
                var onlyInVector = vector.stream().map(ScoredId::productId)
                        .filter(id -> text.stream().noneMatch(t -> t.productId() == id)).findFirst();
                if (onlyInVector.isEmpty()) {
                    continue;
                }
                long id = onlyInVector.get();
                exact.applyLeavingMemoStaleForTest(new EsciTraffic.Write(id, shop.live.get(id), null));
                assertTrue(LuceneExact.same(catalog.search(q, ListKind.TEXT, 111), text), "the text list must be unchanged");
                assertThrows(HelperDifference.class, () -> exact.checkAgainstFullSearch(q));
                return;
            }
            throw new AssertionError("no query had a product only in its vector list");
        }
    }

    @Test
    void sameNeedsEqualIdsAndEqualBits() {
        List<ScoredId> a = List.of(new ScoredId(1, 0.5), new ScoredId(2, 0.25));
        assertTrue(LuceneExact.same(a, List.of(new ScoredId(1, 0.5), new ScoredId(2, 0.25))));
        assertTrue(!LuceneExact.same(a, List.of(new ScoredId(1, 0.5), new ScoredId(2, Math.nextUp(0.25)))));
        assertTrue(!LuceneExact.same(a, List.of(new ScoredId(2, 0.5), new ScoredId(1, 0.25))));
        assertTrue(!LuceneExact.same(a, a.subList(0, 1)));
    }
}
