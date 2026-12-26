package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.ListKind;
import hybridcache.core.Query;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

/**
 * The loop of M6 must count exactly as the simulator's loop: the same events and strategies give the same reads,
 * stale answers, hits, list-searches by cause, entries and bytes. Only the times differ. The simulated workload of D9
 * is used here, with the line-up of M6.
 */
class M6SimulationTest {

    /** The simulator's backend as an exact helper. */
    static class SimFresh implements Fresh {
        private final SimBackend backend;
        private final int depthL;

        SimFresh(SimBackend backend, int depthL) {
            this.backend = backend;
            this.depthL = depthL;
        }

        @Override
        public List<Long> freshTopK(Query query, int depth, int topK, int rrfK) {
            return backend.freshTopK(query, depth, topK, rrfK);
        }

        @Override
        public void checkAgainstFullSearch(Query query) {
            backend.checkAgainstFullSearch(query);
        }

        @Override
        public boolean isShort(Query query) {
            return backend.search(query, ListKind.TEXT, depthL).size() < depthL || backend.search(query, ListKind.VECTOR, depthL).size() < depthL;
        }
    }

    /** The events of the workload, each change applied to the backend before it is handed out, as M6Traffic does. */
    static Iterator<Event> applying(Iterator<Event> events, SimBackend backend) {
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return events.hasNext();
            }

            @Override
            public Event next() {
                Event e = events.next();
                if (e instanceof Event.Write w) {
                    backend.apply(w.change());
                }
                return e;
            }
        };
    }

    static List<Simulation.Entrant> lineUp(Bm25Scoring scoring, SimBackend backend, long budget) {
        SimParams params = D14.PARAMS;
        EntrySize size = MemoryModel.counting(D14.VECTOR_DIMS, D14.LIST_ENTRY_BYTES);
        List<Simulation.Entrant> out = new ArrayList<>();
        out.add(new Simulation.Entrant(new NoCache(params, backend), 0));
        for (long ttl : new long[] {1, 50, 1_000}) {
            out.add(new Simulation.Entrant(new TtlCache(params, ttl, backend, budget, true), budget));
        }
        out.add(new Simulation.Entrant(new DeleteAffectedCache(params, scoring, backend, budget, size), budget));
        out.add(new Simulation.Entrant(new SmallOnlyCache(params, scoring, backend, budget, size), budget));
        return out;
    }

    @ParameterizedTest
    @CsvSource({"0.9, 10, BALANCED, 11", "1.2, 50, PRICE_HEAVY, 12", "0.9, 200, BALANCED, 13"})
    void countsEqualThoseOfTheSimulator(double alpha, int rate, ChangeMix mix, long seed) {
        WorkloadConfig config = new WorkloadConfig(2_000, 400, alpha, rate, mix, seed);
        int warmup = 2_000;
        int measured = 8_000;
        long budget = D14.budgetBytes(150);

        Workload w1 = new Workload(config);
        Bm25Scoring s1 = new Bm25Scoring(w1.startingCatalogue());
        SimBackend b1 = new SimBackend(s1, w1.startingCatalogue(), D14.PARAMS.capacityD() + 1);
        List<StrategyResult> expected = Simulation.run(b1, D14.PARAMS, lineUp(s1, b1, budget), w1.events(warmup + measured), warmup);

        Workload w2 = new Workload(config);
        Bm25Scoring s2 = new Bm25Scoring(w2.startingCatalogue());
        SimBackend b2 = new SimBackend(s2, w2.startingCatalogue(), D14.PARAMS.capacityD() + 1);
        List<Boolean> shortness = new ArrayList<>();
        Fresh fresh = new SimFresh(b2, D14.PARAMS.depthL()) {
            @Override
            public boolean isShort(Query query) {
                boolean s = super.isShort(query);
                shortness.add(s);
                return s;
            }
        };
        List<M6Simulation.Result> actual = M6Simulation.run(fresh, D14.PARAMS, lineUp(s2, b2, budget),
                applying(w2.events(warmup + measured), b2), warmup, 2_000, 100);
        // One call per read; the measured reads are the last ones.
        assertEquals(warmup + measured, shortness.size());
        long expectedShort = shortness.subList(warmup, warmup + measured).stream().filter(x -> x).count();
        assertTrue(expectedShort > 0 && expectedShort < measured, expectedShort + " short reads: the test would not test the count");

        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            StrategyResult e = expected.get(i);
            StrategyResult a = actual.get(i).base();
            assertEquals(e.strategy(), a.strategy());
            assertEquals(e.reads(), a.reads(), e.strategy());
            assertEquals(measured, a.reads(), e.strategy());
            assertEquals(e.staleReads(), a.staleReads(), e.strategy());
            assertEquals(e.hits(), a.hits(), e.strategy());
            assertEquals(e.listSearches(), a.listSearches(), e.strategy());
            assertEquals(e.changes(), a.changes(), e.strategy());
            assertArrayEquals(e.searchesByCause(), a.searchesByCause(), e.strategy());
            assertEquals(e.endEntries(), a.endEntries(), e.strategy());
            assertEquals(e.endBytes(), a.endBytes(), e.strategy());
            M6Simulation.Result r = actual.get(i);
            assertTrue(r.shortSearches() <= a.listSearches() && r.shortInvalidated() <= r.shortSearches(), e.strategy());
            assertEquals(expectedShort, r.shortReads(), e.strategy());
        }
        // The exact strategies are never stale; no cache searches both lists at every read.
        assertEquals(0, actual.getFirst().base().staleReads());
        assertEquals(2L * measured, actual.getFirst().base().listSearches());
        assertEquals(0, actual.getLast().base().staleReads());
        assertEquals(0, actual.get(actual.size() - 2).base().staleReads());
        // Short queries: no cache searches both lists at each such read.
        assertEquals(2 * actual.getFirst().shortReads(), actual.getFirst().shortSearches());
    }

    @Test
    void theCheckRunsAtEveryOneOfTheFirstReadsAndThenAtEveryHundredth() {
        WorkloadConfig config = new WorkloadConfig(500, 100, 0.9, 10, ChangeMix.BALANCED, 21);
        Workload w = new Workload(config);
        Bm25Scoring s = new Bm25Scoring(w.startingCatalogue());
        SimBackend b = new SimBackend(s, w.startingCatalogue(), D14.PARAMS.capacityD() + 1);
        long[] checks = {0};
        Fresh counting = new SimFresh(b, D14.PARAMS.depthL()) {
            @Override
            public void checkAgainstFullSearch(Query query) {
                checks[0]++;
                super.checkAgainstFullSearch(query);
            }
        };
        M6Simulation.run(counting, D14.PARAMS, List.of(new Simulation.Entrant(new NoCache(D14.PARAMS, b), 0)),
                applying(w.events(1_000 + 5_000), b), 1_000, 2_000, 100);
        // 10 during the warm-up (every 100th), all of the first 2,000 measured, and 30 of the other 3,000.
        assertEquals(10 + 2_000 + 30, checks[0]);
    }

    @Test
    void aStaleHelperStopsTheRun() {
        WorkloadConfig config = new WorkloadConfig(500, 50, 1.2, 200, ChangeMix.BALANCED, 22);
        Workload w = new Workload(config);
        Bm25Scoring s = new Bm25Scoring(w.startingCatalogue());
        SimBackend b = new SimBackend(s, w.startingCatalogue(), D14.PARAMS.capacityD() + 1);
        Iterator<Event> events = w.events(5_000);
        Iterator<Event> stale = new Iterator<>() {
            @Override
            public boolean hasNext() {
                return events.hasNext();
            }

            @Override
            public Event next() {
                Event e = events.next();
                if (e instanceof Event.Write wr) {
                    b.applyLeavingMemoStaleForTest(wr.change());
                }
                return e;
            }
        };
        assertThrows(IllegalStateException.class, () -> M6Simulation.run(new SimFresh(b, D14.PARAMS.depthL()), D14.PARAMS,
                List.of(new Simulation.Entrant(new NoCache(D14.PARAMS, b), 0)), stale, 0, 2_000, 100));
    }
}
