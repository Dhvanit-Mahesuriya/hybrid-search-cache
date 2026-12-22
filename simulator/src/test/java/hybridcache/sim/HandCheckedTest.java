package hybridcache.sim;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Small cases whose expected numbers are worked out by hand in the comments. */
class HandCheckedTest {
    static final SimParams P = new SimParams(2, 2, 1, 60); // K = 2, L = 2, R = 1, D = 3
    static final long BIG = 1L << 40;

    /**
     * Products A (text 2, vector 2) and B (text 1, vector 1). Fresh result [A, B] until A is deleted, then [B].
     * Reads happen at logical times 0, 1, 2, 3; the delete comes between reads 0 and 1.
     *
     * ttl-3: miss at 0 (2 searches); hits at 1 and 2 serve [A, B], which is stale; at 3 the entry is 3 old,
     *        so it is refreshed (2 searches). Stale 2 of 4, hits 2, searches 4.
     * clear-all: miss at 0, the delete clears it, miss at 1, hits at 2 and 3. Stale 0, hits 2, searches 4.
     * delete-affected: A sits in both lists, so both are invalidated; read 1 searches both again. Same as clear-all.
     * repair: both lists held every match (exhausted), so removing A needs no refill. Stale 0, hits 3, searches 2.
     * no-cache: 2 searches per read, 8 in total.
     */
    @Test
    void staleRateHitsAndSearches() {
        Query q = ScriptedWorld.query("q");
        ScriptedWorld w = new ScriptedWorld().add(1, 2.0, 2).add(2, 1.0, 1)
                .read(q).delete(1).read(q).read(q).read(q);
        SimBackend backend = w.backend(P);
        List<Simulation.Entrant> lineUp = List.of(
                new Simulation.Entrant(new TtlCache(P, 3, backend, BIG), BIG),
                new Simulation.Entrant(new ClearAllCache(P, backend, BIG), BIG),
                new Simulation.Entrant(new DeleteAffectedCache(P, w.scoring, backend, BIG), BIG),
                new Simulation.Entrant(new RepairStrategy(P, w.scoring, backend, BIG), BIG),
                new Simulation.Entrant(new NoCache(P, backend), 0));

        Map<String, StrategyResult> r = byName(Simulation.run(backend, P, lineUp, w.events.iterator(), 0));

        assertCounts(r.get("ttl-3"), 4, 2, 2, 4);
        assertEquals(0.5, r.get("ttl-3").staleRate());
        assertCounts(r.get("clear-all"), 4, 0, 2, 4);
        assertCounts(r.get("delete-affected"), 4, 0, 2, 4);
        assertCounts(r.get("repair"), 4, 0, 3, 2);
        assertCounts(r.get("no-cache"), 4, 0, 0, 8);
        assertEquals(1, r.get("repair").changes());
        assertEquals(500.0, r.get("repair").listSearchesPer1000());
    }

    /**
     * Delete-affected keeps only the first L = 2 entries. Products A, B, C with text and vector scores 3, 2, 1:
     * stored lists are [A, B]. Inserting D with scores 0 (below the L-th entry) leaves the first L unchanged:
     * no invalidation and no search. Inserting E with text 5 but vector -1 changes only the text list:
     * one search (cost 1), not two.
     */
    @Test
    void deleteAffectedInvalidatesOnlyWhatChanges() {
        Query q = ScriptedWorld.query("q");
        ScriptedWorld w = new ScriptedWorld().add(1, 3.0, 3).add(2, 2.0, 2).add(3, 1.0, 1)
                .read(q).insert(4, 0.0, 0).read(q).insert(5, 5.0, -1).read(q);
        SimBackend backend = w.backend(P);
        DeleteAffectedCache da = new DeleteAffectedCache(P, w.scoring, backend, BIG);
        List<Simulation.Entrant> lineUp = List.of(new Simulation.Entrant(da, BIG));

        StrategyResult r = Simulation.run(backend, P, lineUp, w.events.iterator(), 0).getFirst();

        assertCounts(r, 3, 0, 1, 3); // 2 for the first miss + 1 for the text list after E
    }

    /** Accounted bytes, from the constants in MemoryModel. */
    @Test
    void memoryModelByHand() {
        // 48 overhead + 8 key + 10 results x 8 + 8 timestamp
        assertEquals(144, MemoryModel.ttlEntry(10));
        // 48 + 8 + 80
        assertEquals(136, MemoryModel.clearAllEntry(10));
        // 48 + 8 + 2 terms x 4 + 3 floats x 4 + 20 filter + 2 results x 8 + 2 x 24 headers + 7 entries x 16 + 8 seq
        Query q = new Query("q", Set.of("a", "b"), new float[3], Filter.ANY);
        assertEquals(280, MemoryModel.listEntry(q, 2, 3, 4));
        // 48 + 8 + 3 x 4 + 64 x 4 + 20 + 10 x 8 + 48 + 300 x 16 + 8
        assertEquals(5_280, MemoryModel.fullRepairEntry(10, 150, 64));
        assertEquals(1_500L * 5_280, Strategies.budgetBytes(SimParams.DEFAULT, 1_500));
    }

    /** A TTL cache reports exactly the bytes of what it holds. */
    @Test
    void strategyReportsAccountedBytes() {
        Query q1 = ScriptedWorld.query("q1");
        Query q2 = ScriptedWorld.query("q2");
        ScriptedWorld w = new ScriptedWorld().add(1, 2.0, 2).add(2, 1.0, 1).read(q1).read(q2);
        SimBackend backend = w.backend(P);
        TtlCache ttl = new TtlCache(P, 100, backend, BIG);
        Simulation.run(backend, P, List.of(new Simulation.Entrant(ttl, BIG)), w.events.iterator(), 0);
        assertEquals(2 * MemoryModel.ttlEntry(2), ttl.accountedBytes());
        assertEquals(2, ttl.entries());
    }

    /**
     * Budget for exactly two clear-all entries of 2 results (2 x 64 bytes). Reads q1, q2, q1, q3:
     * q3 evicts q2, the least recently used. Reading q2 again is a miss (2 searches); q1 is still a hit.
     */
    @Test
    void lruEvictsLeastRecentlyUsed() {
        Query q1 = ScriptedWorld.query("q1");
        Query q2 = ScriptedWorld.query("q2");
        Query q3 = ScriptedWorld.query("q3");
        long twoEntries = 2 * MemoryModel.clearAllEntry(2);
        ScriptedWorld w = new ScriptedWorld().add(1, 2.0, 2).add(2, 1.0, 1)
                .read(q1).read(q2).read(q1).read(q3).read(q1).read(q2);
        SimBackend backend = w.backend(P);
        ClearAllCache cache = new ClearAllCache(P, backend, twoEntries);

        StrategyResult r = Simulation.run(backend, P, List.of(new Simulation.Entrant(cache, twoEntries)),
                w.events.iterator(), 0).getFirst();

        // misses: q1, q2, q3, q2 again = 4 x 2 searches; hits: q1 (read 3), q1 (read 5)
        assertCounts(r, 6, 0, 2, 8);
        assertEquals(2, cache.entries());
        assertEquals(twoEntries, cache.accountedBytes());
    }

    @Test
    void lruBudgetUnit() {
        LruBudget lru = new LruBudget(300);
        lru.setSize("a", 100);
        lru.setSize("b", 100);
        lru.setSize("c", 100);
        lru.touch("a");
        lru.setSize("b", 120); // resizing is not a use: b stays least recent
        assertEquals(List.of("b"), lru.evictToFit(null));
        assertEquals(200, lru.totalBytes());
        lru.setSize("d", 500); // larger than the whole budget: everything else goes, then d itself
        assertEquals(List.of("c", "a", "d"), lru.evictToFit("d"));
        assertEquals(0, lru.totalBytes());
    }

    @Test
    void histogramNeverReportsBelowTheTrueValue() {
        LatencyHistogram h = new LatencyHistogram();
        for (long v : new long[]{5, 31, 32, 63, 64, 1_000, 1_000_000}) {
            h.record(v);
            int i = LatencyHistogram.index(v);
            long upper = LatencyHistogram.upperEdge(i);
            org.junit.jupiter.api.Assertions.assertTrue(upper >= v && upper <= v + v / 32, v + " -> " + upper);
        }
        assertEquals(LatencyHistogram.upperEdge(LatencyHistogram.index(1_000_000)), h.percentile(1.0));
    }

    private static void assertCounts(StrategyResult r, long reads, long stale, long hits, long searches) {
        assertEquals(reads, r.reads(), r.strategy() + " reads");
        assertEquals(stale, r.staleReads(), r.strategy() + " stale");
        assertEquals(hits, r.hits(), r.strategy() + " hits");
        assertEquals(searches, r.listSearches(), r.strategy() + " searches");
    }

    private static Map<String, StrategyResult> byName(List<StrategyResult> results) {
        return results.stream().collect(java.util.stream.Collectors.toMap(StrategyResult::strategy, x -> x));
    }

    /** A TTL or clear-all instance that stands for every budget must stop the run if it ever evicts. */
    @Test
    void budgetIndependentStrategiesStopOnEviction() {
        Query q1 = ScriptedWorld.query("q1");
        Query q2 = ScriptedWorld.query("q2");
        ScriptedWorld w = new ScriptedWorld().add(1, 2.0, 2).add(2, 1.0, 1).read(q1).read(q2);
        long oneEntry = MemoryModel.ttlEntry(2);
        for (boolean ttl : new boolean[]{true, false}) {
            SimBackend backend = w.backend(P);
            Strategy strategy = ttl ? new TtlCache(P, 100, backend, oneEntry, true)
                    : new ClearAllCache(P, backend, oneEntry, true);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> Simulation.run(backend, P,
                    List.of(new Simulation.Entrant(strategy, oneEntry, true)), w.events.iterator(), 0), strategy.name());
        }
    }

    /** Causes on the scripted case of staleRateHitsAndSearches. */
    @Test
    void searchesByCause() {
        Query q = ScriptedWorld.query("q");
        ScriptedWorld w = new ScriptedWorld().add(1, 2.0, 2).add(2, 1.0, 1)
                .read(q).delete(1).read(q).read(q).read(q);
        SimBackend backend = w.backend(P);
        List<Simulation.Entrant> lineUp = List.of(
                new Simulation.Entrant(new TtlCache(P, 3, backend, BIG), BIG),
                new Simulation.Entrant(new ClearAllCache(P, backend, BIG), BIG),
                new Simulation.Entrant(new DeleteAffectedCache(P, w.scoring, backend, BIG), BIG),
                new Simulation.Entrant(new NoCache(P, backend), 0));
        Map<String, StrategyResult> r = byName(Simulation.run(backend, P, lineUp, w.events.iterator(), 0));
        assertEquals(2, r.get("ttl-3").searches(SearchCause.FIRST));
        assertEquals(2, r.get("ttl-3").searches(SearchCause.EXPIRED));
        assertEquals(2, r.get("clear-all").searches(SearchCause.FIRST));
        assertEquals(2, r.get("clear-all").searches(SearchCause.CLEARED));
        assertEquals(2, r.get("delete-affected").searches(SearchCause.FIRST));
        assertEquals(2, r.get("delete-affected").searches(SearchCause.INVALIDATED));
        assertEquals(8, r.get("no-cache").searches(SearchCause.NO_CACHE));
    }
}
