package hybridcache.core;

import hybridcache.check.BruteForceOracle;
import hybridcache.check.TableScoring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepairingCacheTest {

    /** A catalogue, a cache and an oracle over the same fixed scores. */
    static final class Fixture {
        final TableScoring scoring = new TableScoring();
        final InMemoryCatalog catalog = new InMemoryCatalog(scoring);
        final BruteForceOracle oracle = new BruteForceOracle(scoring);
        final RepairingCache cache;
        final CacheConfig config;
        long seq = 0;

        Fixture(int k, int l, int r, RefillPolicy policy) {
            config = new CacheConfig(k, l, r, 60, policy);
            cache = new RepairingCache(config, catalog, scoring);
        }

        Fixture put(long id, Double text, double vector, long price, int category) {
            scoring.set(id, text, vector);
            return change(new Change.Upsert(++seq, new Product(id, Set.of(), new float[0], price, category)));
        }

        Fixture put(long id, Double text, double vector) {
            return put(id, text, vector, 100, 0);
        }

        Fixture delete(long id) {
            return change(new Change.Delete(++seq, id));
        }

        Fixture change(Change c) {
            catalog.apply(c);
            cache.apply(c);
            return this;
        }

        List<Long> expected(Query q) {
            return oracle.freshTopK(catalog.liveProducts(), q, config.depthL(), config.topK(), config.rrfK());
        }

        long searches() {
            return cache.stats().listSearches();
        }
    }

    static Query query(Filter filter) {
        return new Query("q", Set.of("x"), new float[0], filter);
    }

    static final Query ANY = query(Filter.ANY);

    @Test
    void missCostsTwoListSearchesAndHitCostsNone() {
        Fixture f = new Fixture(2, 2, 1, RefillPolicy.LAZY).put(1, 1.0, 1).put(2, 2.0, 2);
        f.cache.get(ANY);
        assertEquals(2, f.searches());
        f.cache.get(ANY);
        assertEquals(2, f.searches());
        assertEquals(1, f.cache.stats().misses());
        assertEquals(1, f.cache.stats().hits());
    }

    @ParameterizedTest
    @EnumSource(RefillPolicy.class)
    void priceChangeThatKeepsFilterMembershipChangesNothing(RefillPolicy policy) {
        // L = D = 2, so removing product 2 alone would drop the text list below L.
        Fixture f = new Fixture(2, 2, 0, policy)
                .put(1, 3.0, 9, 100, 0).put(2, 2.0, 8, 100, 0).put(3, 1.0, 7, 100, 0);
        Query q = query(new Filter(Filter.ANY_CATEGORY, 0, 1_000));
        f.cache.get(q);
        CacheEntry entry = f.cache.entry(q).orElseThrow();
        List<ScoredId> textBefore = List.copyOf(entry.list(ListKind.TEXT).entries());
        List<ScoredId> vectorBefore = List.copyOf(entry.list(ListKind.VECTOR).entries());
        Optional<ScoredId> floorBefore = entry.list(ListKind.TEXT).floor();
        long searchesBefore = f.searches();

        f.put(2, 2.0, 8, 500, 0);

        assertEquals(textBefore, entry.list(ListKind.TEXT).entries());
        assertEquals(vectorBefore, entry.list(ListKind.VECTOR).entries());
        assertEquals(floorBefore, entry.list(ListKind.TEXT).floor());
        assertEquals(searchesBefore, f.searches(), "no search on apply");
        assertEquals(f.expected(q), f.cache.get(q));
        assertEquals(searchesBefore, f.searches(), "no search on read");
    }

    @Test
    void priceChangeMovesProductOutOfAndIntoFilter() {
        Fixture f = new Fixture(3, 3, 1, RefillPolicy.LAZY)
                .put(1, 3.0, 3, 100, 0).put(2, 2.0, 2, 100, 0).put(3, 1.0, 1, 100, 0);
        Query q = query(new Filter(Filter.ANY_CATEGORY, 0, 200));
        assertEquals(List.of(1L, 2L, 3L), f.cache.get(q));

        f.put(1, 3.0, 3, 300, 0);
        assertEquals(List.of(2L, 3L), f.cache.get(q));
        assertEquals(f.expected(q), f.cache.get(q));

        f.put(1, 3.0, 3, 150, 0);
        assertEquals(List.of(1L, 2L, 3L), f.cache.get(q));
        assertEquals(2, f.searches(), "lists were exhausted, so no refill was needed");
    }

    /** Text list [1, 2] with 3 below the floor; vector list [3, 2] with 1 below the floor. L = D = 2. */
    static Fixture shortTextList(RefillPolicy policy) {
        Fixture f = new Fixture(2, 2, 0, policy).put(1, 3.0, 1).put(2, 2.0, 2).put(3, 1.0, 3);
        f.cache.get(ANY);
        return f;
    }

    @Test
    void lazyRefillWaitsForReadAndSearchesOnlyTheShortList() {
        Fixture f = shortTextList(RefillPolicy.LAZY);
        f.delete(1);
        assertEquals(2, f.searches(), "lazy: no search while applying");

        assertEquals(f.expected(ANY), f.cache.get(ANY));
        assertEquals(3, f.searches(), "one refill, text list only");
        assertEquals(1, f.cache.stats().refills());
    }

    @Test
    void changesKeepApplyingToAShortList() {
        Fixture f = shortTextList(RefillPolicy.LAZY);
        f.delete(1);
        f.put(4, 5.0, 0);

        assertEquals(f.expected(ANY), f.cache.get(ANY));
        assertEquals(2, f.searches(), "the insert brought the text list back to L, so no refill");
    }

    @Test
    void eagerRefillSearchesImmediately() {
        Fixture f = shortTextList(RefillPolicy.EAGER);
        f.delete(1);
        assertEquals(3, f.searches());
        assertEquals(f.expected(ANY), f.cache.get(ANY));
        assertEquals(3, f.searches());
    }

    @Test
    void duplicateChangeIsIgnored() {
        Fixture f = new Fixture(2, 2, 1, RefillPolicy.LAZY).put(1, 1.0, 1);
        f.cache.get(ANY);
        Change insert = new Change.Upsert(++f.seq, new Product(2, Set.of(), new float[0], 100, 0));
        f.scoring.set(2, 2.0, 2);
        f.change(insert);
        f.delete(2);

        f.cache.apply(insert);

        assertEquals(List.of(1L), f.cache.get(ANY));
        assertEquals(f.expected(ANY), f.cache.get(ANY));
    }

    @Test
    void filterMatchingNothingStaysEmptyWithoutSearching() {
        Fixture f = new Fixture(2, 2, 1, RefillPolicy.EAGER).put(1, 1.0, 1).put(2, 2.0, 2);
        Query nothing = query(new Filter(99, 0, Long.MAX_VALUE));
        assertEquals(List.of(), f.cache.get(nothing));
        f.put(3, 3.0, 3).delete(1).put(2, 5.0, 5);
        assertEquals(List.of(), f.cache.get(nothing));
        assertEquals(2, f.searches());
        CacheEntry entry = f.cache.entry(nothing).orElseThrow();
        assertTrue(entry.list(ListKind.TEXT).exhausted());
        assertTrue(entry.list(ListKind.VECTOR).exhausted());
    }

    /**
     * End-to-end version of the 29/1260 tie: x at text rank 80 and vector rank 3, y at text rank 30
     * and vector rank 24. Both ID orders are run, so one of them contradicts the order of the doubles.
     */
    @ParameterizedTest
    @EnumSource(RefillPolicy.class)
    void exactRrfTieThroughTheCache(RefillPolicy policy) {
        assertTieThroughCache(policy, 5, 9);
        assertTieThroughCache(policy, 9, 5);
    }

    private static void assertTieThroughCache(RefillPolicy policy, long x, long y) {
        Fixture f = new Fixture(80, 80, 5, policy);
        for (int rank = 1; rank <= 80; rank++) {
            if (rank != 80 && rank != 30) {
                f.put(1000 + rank, 1000.0 - rank, -1000 - rank); // text-only filler, last in vector order
            }
            if (rank != 3 && rank != 24) {
                f.put(2000 + rank, null, 1000 - rank); // vector-only filler
            }
        }
        f.put(x, 1000.0 - 80, 1000 - 3);
        f.put(y, 1000.0 - 30, 1000 - 24);

        List<Long> got = f.cache.get(ANY);

        assertEquals(f.expected(ANY), got);
        int ix = got.indexOf(x);
        int iy = got.indexOf(y);
        assertEquals(1, Math.abs(ix - iy));
        assertTrue(x < y ? ix < iy : iy < ix, "exact tie goes to the lower product ID");
    }

    @Test
    void emptyCatalogThenInsert() {
        Fixture f = new Fixture(2, 2, 1, RefillPolicy.LAZY);
        assertEquals(List.of(), f.cache.get(ANY));
        f.put(1, 1.0, 1);
        assertEquals(List.of(1L), f.cache.get(ANY));
        assertEquals(2, f.searches());
    }

    /**
     * apply reports exactly the entries whose lists changed, so a caller can re-measure only those.
     * Query "cheap" sees only products priced at most 150; product 1 is cheap, product 2 is not.
     */
    @Test
    void applyReportsOnlyEntriesWhoseListsChanged() {
        Fixture f = new Fixture(2, 2, 1, RefillPolicy.LAZY).put(1, 1.0, 1, 100, 0).put(2, 2.0, 2, 200, 0);
        Query all = new Query("all", Set.of("x"), new float[0], Filter.ANY);
        Query cheap = new Query("cheap", Set.of("x"), new float[0], new Filter(Filter.ANY_CATEGORY, 0, 150));
        f.cache.get(all);
        f.cache.get(cheap);

        f.scoring.set(3, 3.0, 3);
        Change insertExpensive = new Change.Upsert(++f.seq, new Product(3, Set.of(), new float[0], 300, 0));
        f.catalog.apply(insertExpensive);
        assertEquals(List.of("all"), keys(f.cache.apply(insertExpensive)));

        Change samePrice = new Change.Upsert(++f.seq, new Product(3, Set.of(), new float[0], 310, 0));
        f.catalog.apply(samePrice);
        assertEquals(List.of(), keys(f.cache.apply(samePrice)), "same scores, same filter membership: nothing changed");

        Change deleteCheap = new Change.Delete(++f.seq, 1);
        f.catalog.apply(deleteCheap);
        assertEquals(List.of("all", "cheap"), keys(f.cache.apply(deleteCheap)));
    }

    private static List<String> keys(List<CacheEntry> entries) {
        return entries.stream().map(e -> e.query().key()).sorted().toList();
    }
}
