package hybridcache.core;

import hybridcache.check.BruteForceOracle;
import hybridcache.check.TableScoring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Written by the adversarial review at the end of M1 (an independent subagent tried to break the claim).
 * bug_* tests: defects it confirmed. They now expect a clear IllegalArgumentException for the bad input.
 * probe_* tests tried to break the claim and pass. gap_* tests pin behaviour outside the M1 claim.
 */
class AdversarialTest {

    // ---------------------------------------------------------------- helpers

    private static final class Rig {
        final Scoring scoring;
        final InMemoryCatalog catalog;
        final BruteForceOracle oracle;
        final RepairingCache cache;
        final CacheConfig config;
        long seq = 0;

        Rig(CacheConfig config, Scoring scoring) {
            this.config = config;
            this.scoring = scoring;
            this.catalog = new InMemoryCatalog(scoring);
            this.oracle = new BruteForceOracle(scoring);
            this.cache = new RepairingCache(config, catalog, scoring);
        }

        void change(Change c) {
            catalog.apply(c);
            cache.apply(c);
        }

        List<Long> expected(Query q) {
            return oracle.freshTopK(catalog.liveProducts(), q, config.depthL(), config.topK(), config.rrfK());
        }

        void checkAll(String where) {
            for (CacheEntry e : cache.entries()) {
                Optional<String> broken = oracle.checkInvariant(e, catalog.liveProducts(), config.capacityD());
                if (broken.isPresent()) {
                    throw new AssertionError(where + " " + e.query().key() + ": " + broken.get());
                }
            }
        }
    }

    private static Product p(long id, long price, int category) {
        return new Product(id, Set.of(), new float[0], price, category);
    }

    private static Query q(String key, Filter f) {
        return new Query(key, Set.of("x"), new float[0], f);
    }

    // ---------------------------------------------------------------- confirmed bugs, now rejected inputs

    /**
     * Found by the review: CacheConfig accepted any rrfK, and rrfK = 2,000,000 overflowed the exact
     * RRF comparison inside get(). rrfK is now limited to CacheConfig.MAX_RRF_K.
     */
    @Test
    void bug_largeRrfKOverflowsExactComparison() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(2, 2, 0, 2_000_000, RefillPolicy.LAZY));
        assertTrue(e.getMessage().contains("rrfK"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(2, 2, 0, CacheConfig.MAX_RRF_K + 1, RefillPolicy.LAZY));
        assertDoesNotThrow(() -> new CacheConfig(2, 2, 0, CacheConfig.MAX_RRF_K, RefillPolicy.LAZY));
    }

    /**
     * Found by the review: L + R near Integer.MAX_VALUE overflowed capacityD() + 1 on the first miss.
     * L and R are now limited to CacheConfig.MAX_LIST_SIZE each.
     */
    @Test
    void bug_capacityOverflowCrashesOnFirstMiss() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(1, 1, Integer.MAX_VALUE - 1, 60, RefillPolicy.LAZY));
        assertTrue(e.getMessage().contains("R="), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(1, CacheConfig.MAX_LIST_SIZE + 1, 0, 60, RefillPolicy.LAZY));
        assertDoesNotThrow(() -> new CacheConfig(1, CacheConfig.MAX_LIST_SIZE, CacheConfig.MAX_LIST_SIZE, 60,
                RefillPolicy.LAZY));
    }

    /**
     * Found by the review: Filter(-2, ...) meant "category -2" to the core but "any" to the checker.
     * Categories below -1 are now rejected.
     */
    @Test
    void bug_negativeCategoryOtherThanMinusOne_coreAndOracleDisagree() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new Filter(-2, Long.MIN_VALUE, Long.MAX_VALUE));
        assertTrue(e.getMessage().contains("category"), e.getMessage());
        assertDoesNotThrow(() -> new Filter(Filter.ANY_CATEGORY, 0, 10));
    }

    // ---------------------------------------------------------------- probes (expected to pass)

    /** Floor product deleted, then re-inserted with the same key, a better key and a worse key. */
    @Test
    void probe_floorProductDeletedAndReinserted() {
        TableScoring s = new TableScoring();
        Rig rig = new Rig(new CacheConfig(1, 2, 0, 60, RefillPolicy.LAZY), s);
        for (long id = 1; id <= 4; id++) {
            s.set(id, 10.0 - id, 10.0 - id);
            rig.change(new Change.Upsert(++rig.seq, p(id, 100, 0)));
        }
        Query query = q("q", Filter.ANY);
        assertEquals(rig.expected(query), rig.cache.get(query)); // lists [1,2], floor = 2
        rig.change(new Change.Delete(++rig.seq, 2));
        rig.checkAll("after delete floor");
        rig.change(new Change.Upsert(++rig.seq, p(2, 100, 0))); // same key as floor
        rig.checkAll("after reinsert same key");
        assertEquals(rig.expected(query), rig.cache.get(query));
        rig.change(new Change.Delete(++rig.seq, 2));
        s.set(2, 6.5, 6.5); // now ranks below 3 (score 7), i.e. below the floor
        rig.change(new Change.Upsert(++rig.seq, p(2, 100, 0)));
        rig.checkAll("after reinsert worse key");
        assertEquals(rig.expected(query), rig.cache.get(query));
        rig.change(new Change.Delete(++rig.seq, 2));
        s.set(2, 20.0, 20.0);
        rig.change(new Change.Upsert(++rig.seq, p(2, 100, 0)));
        rig.checkAll("after reinsert better key");
        assertEquals(rig.expected(query), rig.cache.get(query));
    }

    /** An update that moves a product within a list held at exactly L entries must not refill (EAGER). */
    @Test
    void probe_updateAtExactlyLDoesNotRefillBetweenDeleteAndInsert() {
        TableScoring s = new TableScoring();
        Rig rig = new Rig(new CacheConfig(2, 2, 0, 60, RefillPolicy.EAGER), s);
        for (long id = 1; id <= 3; id++) {
            s.set(id, 10.0 - id, 10.0 - id);
            rig.change(new Change.Upsert(++rig.seq, p(id, 100, 0)));
        }
        Query query = q("q", Filter.ANY);
        rig.cache.get(query);
        long before = rig.cache.stats().listSearches();
        s.set(1, 20.0, 20.0); // moves up, still in list
        rig.change(new Change.Upsert(++rig.seq, p(1, 100, 0)));
        assertEquals(before, rig.cache.stats().listSearches());
        assertEquals(rig.expected(query), rig.cache.get(query));
        rig.checkAll("after move");
    }

    /** -0.0 and 0.0 must tie and fall to product ID, in the cache and in fresh search. */
    @Test
    void probe_negativeZeroTiesWithZero() {
        TableScoring s = new TableScoring();
        Rig rig = new Rig(new CacheConfig(2, 2, 0, 60, RefillPolicy.LAZY), s);
        s.set(5, 0.0, 0.0);
        rig.change(new Change.Upsert(++rig.seq, p(5, 100, 0)));
        s.set(3, -0.0, -0.0);
        rig.change(new Change.Upsert(++rig.seq, p(3, 100, 0)));
        s.set(4, -1.0, -1.0);
        rig.change(new Change.Upsert(++rig.seq, p(4, 100, 0)));
        Query query = q("q", Filter.ANY);
        assertEquals(List.of(3L, 5L), rig.cache.get(query));
        assertEquals(rig.expected(query), rig.cache.get(query));
        // product 7 enters with -0.0: ranks after 5 and 3 (tie, higher id) -> below floor 5
        s.set(7, -0.0, -0.0);
        rig.change(new Change.Upsert(++rig.seq, p(7, 100, 0)));
        rig.checkAll("after -0.0 insert");
        // product 1 enters with -0.0: ranks first (tie, lowest id)
        s.set(1, -0.0, -0.0);
        rig.change(new Change.Upsert(++rig.seq, p(1, 100, 0)));
        rig.checkAll("after -0.0 insert low id");
        assertEquals(rig.expected(query), rig.cache.get(query));
    }

    /** Deletes and upserts of products the cache never saw, and deletes of already-deleted products. */
    @Test
    void probe_changesForUnknownProducts() {
        TableScoring s = new TableScoring();
        Rig rig = new Rig(new CacheConfig(1, 1, 1, 60, RefillPolicy.LAZY), s);
        Query query = q("q", new Filter(0, 0, 200));
        assertEquals(List.of(), rig.cache.get(query));
        rig.change(new Change.Delete(++rig.seq, 42));
        s.set(9, null, 1.0);
        rig.change(new Change.Upsert(++rig.seq, p(9, 500, 0))); // fails price filter
        rig.change(new Change.Upsert(++rig.seq, p(9, 150, 0))); // now passes (update, not insert)
        rig.checkAll("after filter entry");
        assertEquals(rig.expected(query), rig.cache.get(query));
        rig.change(new Change.Upsert(++rig.seq, p(9, 150, 1))); // category change leaves filter
        rig.change(new Change.Delete(++rig.seq, 9));
        rig.change(new Change.Delete(++rig.seq, 9));
        rig.checkAll("after double delete");
        assertEquals(rig.expected(query), rig.cache.get(query));
    }

    /**
     * Random workload aimed at what OpsRunner never generates: product IDs re-used after deletion,
     * upserts/deletes of non-live IDs, -0.0 scores, query-dependent scores, and changes with a
     * duplicate or older seq delivered to both catalog and cache.
     */
    @ParameterizedTest
    @EnumSource(RefillPolicy.class)
    void probe_randomWithReusedIdsAndNegativeZero(RefillPolicy policy) {
        // score = f(query vector, product vector, product terms): depends only on query and product
        Scoring scoring = (kind, query, product) -> {
            if (kind == ListKind.TEXT) {
                boolean shares = query.terms().stream().anyMatch(product.terms()::contains);
                return shares ? OptionalDouble.of((double) query.vector()[1] * product.vector()[1]) : OptionalDouble.empty();
            }
            return OptionalDouble.of((double) query.vector()[0] * product.vector()[0]);
        };
        float[] vals = {-0.0f, 0.0f, 1.0f, -1.0f, 2.0f};
        for (long seed = 1; seed <= 400; seed++) {
            Random rnd = new Random(seed);
            int l = 1 + rnd.nextInt(4);
            int r = rnd.nextInt(3);
            int k = 1 + rnd.nextInt(l);
            int rrfK = rnd.nextBoolean() ? 0 : 60;
            Rig rig = new Rig(new CacheConfig(k, l, r, rrfK, policy), scoring);
            List<Query> queries = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                Set<String> terms = rnd.nextBoolean() ? Set.of("a") : Set.of("a", "b");
                Filter f = switch (rnd.nextInt(3)) {
                    case 0 -> Filter.ANY;
                    case 1 -> new Filter(rnd.nextInt(2), 1, 3);
                    default -> new Filter(Filter.ANY_CATEGORY, 2, 2);
                };
                queries.add(new Query("q" + i, terms,
                        new float[]{vals[rnd.nextInt(vals.length)], vals[rnd.nextInt(vals.length)]}, f));
            }
            List<Change> history = new ArrayList<>();
            for (int op = 0; op < 300; op++) {
                int w = rnd.nextInt(100);
                long id = 1 + rnd.nextInt(8); // small pool: re-inserts and non-live ids are common
                Change c = null;
                if (w < 40) {
                    Set<String> terms = switch (rnd.nextInt(3)) {
                        case 0 -> Set.of("a");
                        case 1 -> Set.of("b");
                        default -> Set.of("c");
                    };
                    c = new Change.Upsert(++rig.seq, new Product(id, terms,
                            new float[]{vals[rnd.nextInt(vals.length)], vals[rnd.nextInt(vals.length)]},
                            1 + rnd.nextInt(3), rnd.nextInt(2)));
                } else if (w < 60) {
                    c = new Change.Delete(++rig.seq, id);
                } else if (w < 65 && !history.isEmpty()) {
                    c = history.get(rnd.nextInt(history.size())); // old seq, to both
                } else {
                    Query query = queries.get(rnd.nextInt(queries.size()));
                    List<Long> exp = rig.expected(query);
                    List<Long> got = rig.cache.get(query);
                    if (!exp.equals(got)) {
                        throw new AssertionError("seed=" + seed + " op=" + op + " " + policy + " " + rig.config
                                + " query " + query.key() + ": cache " + got + " fresh " + exp);
                    }
                }
                if (c != null) {
                    history.add(c);
                    rig.change(c);
                    rig.checkAll("seed=" + seed + " op=" + op);
                }
            }
            for (Query query : queries) {
                assertEquals(rig.expected(query), rig.cache.get(query), "seed=" + seed + " final");
            }
        }
    }

    // ---------------------------------------------------------------- gaps outside the M1 claim (pass)

    /**
     * Outside M1 (needs the M4 pending/buffer protocol): a lazy refill searches the backend at its
     * current seq but leaves lastAppliedSeq unchanged. If the backend is ahead of the cache, the entry
     * mixes states and breaks the Section 3.6 promise for its lastAppliedSeq.
     * Here: after change 5 the entry says lastAppliedSeq=4, but returns [3] (state after change 5),
     * while a fresh search after change 4 gives [2].
     */
    @Test
    void gap_lazyRefillWhileBackendAheadBreaksSeqPromise() {
        TableScoring s = new TableScoring();
        Rig rig = new Rig(new CacheConfig(1, 1, 0, 60, RefillPolicy.LAZY), s);
        for (long id = 1; id <= 3; id++) {
            s.set(id, 10.0 - id, 10.0 - id);
            rig.change(new Change.Upsert(++rig.seq, p(id, 100, 0)));
        }
        Query query = q("q", Filter.ANY);
        assertEquals(List.of(1L), rig.cache.get(query));
        rig.change(new Change.Delete(4, 1)); // lists empty, refill pending
        rig.catalog.apply(new Change.Delete(5, 2)); // backend ahead; cache has not seen 5 yet
        List<Long> got = rig.cache.get(query);
        assertEquals(4, rig.cache.entry(query).orElseThrow().lastAppliedSeq());
        assertEquals(List.of(3L), got); // the 3.6 promise for seq 4 would be [2]
    }
}
