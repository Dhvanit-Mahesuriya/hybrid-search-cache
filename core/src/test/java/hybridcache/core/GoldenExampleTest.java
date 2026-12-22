package hybridcache.core;

import hybridcache.check.TableScoring;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Section 1 of the brief: N enters at text rank 2, never reaches the final top 2, yet flips its order.
 * L = 4, K = 2.
 */
class GoldenExampleTest {
    static final long A = 1, B = 2, C = 3, D = 4, E = 5, F = 6, N = 7;

    @Test
    void fuseFlipsOrderWithoutTheNewProduct() {
        List<Long> before = Rrf.fuse(List.of(A, B, E, F), List.of(C, B, D, A), 4, 2, 60);
        List<Long> after = Rrf.fuse(List.of(A, N, B, E), List.of(C, B, D, A), 4, 2, 60);

        assertEquals(List.of(B, A), before);
        assertEquals(List.of(A, B), after);
    }

    @Test
    void repairingCacheFollowsTheFlip() {
        TableScoring scoring = new TableScoring()
                .set(A, 10.0, 7).set(B, 9.0, 9).set(E, 8.0, 3).set(F, 7.0, 2)
                .set(C, null, 10).set(D, null, 8);
        InMemoryCatalog catalog = new InMemoryCatalog(scoring);
        for (long id : List.of(A, B, C, D, E, F)) {
            catalog.apply(new Change.Upsert(id, product(id)));
        }
        RepairingCache cache = new RepairingCache(new CacheConfig(2, 4, 1, 60, RefillPolicy.LAZY), catalog, scoring);
        Query q = new Query("q", Set.of("x"), new float[0], Filter.ANY);

        assertEquals(List.of(B, A), cache.get(q));

        scoring.set(N, 9.5, 1);
        Change insertN = new Change.Upsert(100, product(N));
        catalog.apply(insertN);
        cache.apply(insertN);

        assertEquals(List.of(A, B), cache.get(q));
        assertEquals(2, cache.stats().listSearches(), "only the first miss searched");
    }

    static Product product(long id) {
        return new Product(id, Set.of(), new float[0], 100, 0);
    }
}
