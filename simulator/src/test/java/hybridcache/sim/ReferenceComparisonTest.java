package hybridcache.sim;

import hybridcache.core.Product;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compares every count of the simulator with RefSimulation, a second implementation of all five strategies
 * written by a separate agent from D9 and D13 only, without reading the strategy classes (review item 2a).
 * All three mixes, two budgets, and R = 0, 5 and 50. R = 0 makes every delete from a full list need a refill.
 */
class ReferenceComparisonTest {
    static final long[] BUDGET_ENTRIES = {10, 30}; // the smaller still holds every TTL entry (60 x 144 bytes)
    static long totalRefillsAtR0 = 0;

    static Stream<Arguments> cases() {
        List<Arguments> out = new ArrayList<>();
        for (ChangeMix mix : ChangeMix.values()) {
            for (int r : new int[]{0, 5, 50}) {
                out.add(Arguments.of(mix, r));
            }
        }
        return out.stream();
    }

    @ParameterizedTest
    @MethodSource("cases")
    void everyCountMatchesTheReference(ChangeMix mix, int spareR) {
        SimParams params = new SimParams(10, 20, spareR, 60);
        WorkloadConfig config = new WorkloadConfig(300, 60, 0.9, 120, mix, 31 + spareR);
        Workload workload = new Workload(config);
        List<Product> start = List.copyOf(workload.startingCatalogue());
        List<Event> events = new ArrayList<>();
        for (Iterator<Event> it = workload.events(2_500); it.hasNext(); ) {
            events.add(it.next());
        }
        Bm25Scoring scoring = new Bm25Scoring(start);
        long[] budgets = new long[BUDGET_ENTRIES.length];
        for (int i = 0; i < budgets.length; i++) {
            budgets[i] = BUDGET_ENTRIES[i] * MemoryModel.fullRepairEntry(params.topK(), params.capacityD(), TextAndVectorModel.DIM);
        }
        long warmup = 200;

        SimBackend backend = new SimBackend(scoring, start, params.capacityD() + 1);
        List<StrategyResult> ours = Simulation.run(backend, params,
                Strategies.lineUp(params, scoring, backend, budgets), events.iterator(), warmup);
        List<RefSimulation.RefCounts> ref = RefSimulation.run(start, events, scoring, params.topK(), params.depthL(),
                params.spareR(), params.rrfK(), budgets, warmup);

        int compared = 0;
        for (RefSimulation.RefCounts expected : ref) {
            StrategyResult got = ours.stream().filter(r -> r.strategy().equals(expected.strategy())
                    && (r.budgetIndependent() || r.budgetBytes() == expected.budgetBytes())).findFirst().orElseThrow();
            String what = mix + " R=" + spareR + " " + expected.strategy() + " budget=" + expected.budgetBytes();
            assertEquals(expected.reads(), got.reads(), what + " reads");
            assertEquals(expected.staleReads(), got.staleReads(), what + " stale");
            assertEquals(expected.hits(), got.hits(), what + " hits");
            assertEquals(expected.listSearches(), got.listSearches(), what + " searches");
            assertEquals(expected.changes(), got.changes(), what + " changes");
            if (!got.budgetIndependent()) { // a budget-independent row stands for all budgets, measured at the smallest
                assertEquals(expected.endEntries(), got.endEntries(), what + " entries");
                assertEquals(expected.endBytes(), got.endBytes(), what + " bytes");
            }
            compared++;
        }
        assertEquals(1 + BUDGET_ENTRIES.length * (Strategies.TTL_SWEEP.length + 3), compared);

        StrategyResult smallRepair = ours.stream().filter(r -> r.strategy().equals("repair")
                && r.budgetBytes() == budgets[0]).findFirst().orElseThrow();
        assertTrue(smallRepair.searches(SearchCause.EVICTED) > 0, "the small budget must evict: " + mix + " R=" + spareR);
        long refills = ours.stream().filter(r -> r.strategy().equals("repair")).mapToLong(r -> r.searches(SearchCause.REFILL)).sum();
        System.out.println("ReferenceComparisonTest " + mix + " R=" + spareR + " repair refills=" + refills
                + " evicted searches (small budget)=" + smallRepair.searches(SearchCause.EVICTED));
        if (spareR == 0) {
            assertTrue(refills > 0, "R = 0 must trigger refills: " + mix);
        }
    }
}
