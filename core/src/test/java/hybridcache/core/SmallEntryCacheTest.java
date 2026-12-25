package hybridcache.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hybridcache.check.TableScoring;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Small entries only, on cases small enough to check by hand. L = 4, K = 2, as in the golden example. */
class SmallEntryCacheTest {
    static final long A = 1, B = 2, C = 3, D = 4, E = 5, F = 6, N = 7;
    static final long BIG = 1_000;

    private final TableScoring scores = new TableScoring()
            .set(A, 10.0, 7).set(B, 9.0, 9).set(E, 8.0, 3).set(F, 7.0, 2).set(C, null, 10).set(D, null, 8);
    private boolean scoringFails = false;
    private long epoch = 1;
    private final Scoring scoring = (kind, query, product) -> {
        if (scoringFails) {
            throw new IllegalStateException("scoring failed");
        }
        return score(kind, query, product);
    };
    private final InMemoryCatalog catalog = new InMemoryCatalog(scoring);
    private final List<String> removed = new ArrayList<>();

    private OptionalDouble score(ListKind kind, Query query, Product product) {
        return scores.score(kind, query, product);
    }

    SmallEntryCacheTest() {
        for (long id : List.of(A, B, C, D, E, F)) {
            catalog.apply(new Change.Upsert(id, product(id)));
        }
    }

    @Test
    void goldenExample() {
        SmallEntryCache cache = cache(BIG);
        assertEquals(List.of(B, A), cache.get(query("q")));

        scores.set(N, 9.5, 1); // text rank 2, never in the top 2, but it swaps A and B
        apply(cache, new Change.Upsert(100, product(N)), null);
        assertEquals(List.of("q CHANGED"), removed);
        assertEquals(List.of(A, B), cache.get(query("q")));
        assertEquals(new CacheStats(0, 2, 4, 0), cache.stats());
    }

    @Test
    void aProductBelowPlaceLChangesNothing() {
        SmallEntryCache cache = cache(BIG);
        cache.get(query("q"));
        scores.set(N, 6.0, 1); // text rank 5, vector rank 7
        apply(cache, new Change.Upsert(100, product(N)), null);
        apply(cache, new Change.Delete(101, N), product(N));
        assertEquals(List.of(B, A), cache.get(query("q")));
        assertEquals(new CacheStats(1, 1, 2, 0), cache.stats());
        assertEquals(List.of(), removed);
    }

    /** F is at place L of the text list. Without it another product could move up, so the entry must go. */
    @Test
    void theProductAtPlaceLCounts() {
        SmallEntryCache cache = cache(BIG);
        cache.get(query("q"));
        apply(cache, new Change.Delete(100, F), product(F));
        assertEquals(List.of("q CHANGED"), removed);
    }

    @Test
    void anOldChangeHasNoEffect() {
        SmallEntryCache cache = cache(BIG);
        cache.get(query("q"));
        apply(cache, new Change.Delete(100, B), product(B));
        cache.get(query("q"));
        cache.apply(new Change.Delete(100, B), product(B)); // delivered twice
        cache.apply(new Change.Upsert(3, product(C)), null); // older than the cache itself
        assertEquals(1, cache.size());
        assertEquals(List.of("q CHANGED"), removed);
    }

    @Test
    void theOldVersionMustBeOfTheSameProduct() {
        SmallEntryCache cache = cache(BIG);
        assertThrows(IllegalArgumentException.class, () -> cache.apply(new Change.Delete(100, A), product(B)));
        assertThrows(IllegalArgumentException.class, () -> cache.apply(new Change.Upsert(100, product(A)), product(B)));
    }

    @Test
    void ifScoringFailsTheCacheIsEmptied() {
        SmallEntryCache cache = cache(BIG);
        cache.get(query("q"));
        Change change = new Change.Delete(100, B);
        catalog.apply(change);
        scoringFails = true;
        assertThrows(IllegalStateException.class, () -> cache.apply(change, product(B)));
        scoringFails = false;
        assertEquals(0, cache.size());
        assertEquals(0, cache.totalBytes());
        assertEquals(List.of("q CHANGED"), removed);
        assertEquals(1, cache.emptiedAfterErrors());
        // The caller goes on without repeating the change. The answers must still be right.
        List<Long> fresh = cache.get(query("q"));
        assertFalse(fresh.contains(B));
        cache.apply(change, product(B)); // repeated at once: no effect, and none is needed
        assertEquals(1, cache.size());
        scores.set(N, null, 1); // no text match, and below place L of the vector list
        apply(cache, new Change.Upsert(101, product(N)), null);
        cache.apply(change, product(B)); // repeated late: the same
        assertEquals(1, cache.size());
        assertEquals(fresh, cache.get(query("q")));
    }

    @Test
    void aNegativeBudgetIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> cache(-1));
    }

    /**
     * In a new epoch the same product has another score, without any change. Here D becomes first in both lists.
     * A has places 2 and 4 (1/62 + 1/64), B has 3 and 3 (1/63 + 1/63), so A is just ahead of B.
     */
    @Test
    void anEntryOfAnOlderEpochIsAMiss() {
        SmallEntryCache cache = cache(BIG);
        assertEquals(List.of(B, A), cache.get(query("q")));
        epoch = 2;
        scores.set(D, 20.0, 20);
        assertEquals(List.of(D, A), cache.get(query("q")));
        assertEquals(List.of("q OUTDATED"), removed);
        assertEquals(new CacheStats(0, 2, 4, 0), cache.stats());
        assertEquals(List.of(D, A), cache.get(query("q")));
        assertEquals(new CacheStats(1, 2, 4, 0), cache.stats());
        assertEquals(1, cache.size());
    }

    /** Old and new scores cannot be compared, so a change does not look at entries of an older epoch at all. */
    @Test
    void aChangeDoesNotScoreEntriesOfAnOlderEpoch() {
        SmallEntryCache cache = cache(BIG);
        cache.get(query("q"));
        epoch = 2;
        catalog.apply(new Change.Delete(100, B));
        scoringFails = true;
        cache.apply(new Change.Delete(100, B), product(B));
        assertEquals(List.of(), removed);
    }

    /** Entries of an older epoch still take memory until they are read or evicted. They go first: nobody reads them. */
    @Test
    void entriesOfAnOlderEpochAreEvictedFirst() {
        SmallEntryCache cache = cache(2);
        cache.get(query("a"));
        cache.get(query("b"));
        epoch = 2;
        cache.get(query("c"));
        cache.get(query("d"));
        assertEquals(List.of("a EVICTED", "b EVICTED"), removed);
        cache.get(query("c"));
        assertEquals(new CacheStats(1, 4, 8, 0), cache.stats());
    }

    @Test
    void theEntryReadLongestAgoIsEvicted() {
        SmallEntryCache cache = cache(2);
        cache.get(query("a"));
        cache.get(query("b"));
        cache.get(query("a"));
        cache.get(query("c"));
        assertEquals(List.of("b EVICTED"), removed);
        assertEquals(2, cache.totalBytes());
    }

    @Test
    void withoutMemoryEveryReadSearches() {
        SmallEntryCache cache = cache(0);
        assertEquals(List.of(B, A), cache.get(query("q")));
        assertEquals(List.of(B, A), cache.get(query("q")));
        assertEquals(new CacheStats(0, 2, 4, 0), cache.stats());
        assertEquals(0, cache.size());
    }

    private void apply(SmallEntryCache cache, Change change, Product before) {
        catalog.apply(change);
        cache.apply(change, before);
    }

    /** Every entry counts as one byte, so the budget is a number of entries. */
    private SmallEntryCache cache(long budget) {
        return new SmallEntryCache(new CacheConfig(2, 4, 0, 60, RefillPolicy.LAZY), backend, scoring, budget,
                entry -> 1, (key, why) -> removed.add(key + " " + why));
    }

    /** The catalogue, with an epoch number that a test can change. */
    private final SearchBackend backend = new SearchBackend() {
        @Override
        public List<ScoredId> search(Query query, ListKind kind, int limit) {
            return catalog.search(query, kind, limit);
        }

        @Override
        public long seq() {
            return catalog.seq();
        }

        @Override
        public long epoch() {
            return epoch;
        }
    };

    private static Query query(String key) {
        return new Query(key, Set.of("x"), new float[0], Filter.ANY);
    }

    private static Product product(long id) {
        return new Product(id, Set.of(), new float[0], 100, 0);
    }
}
