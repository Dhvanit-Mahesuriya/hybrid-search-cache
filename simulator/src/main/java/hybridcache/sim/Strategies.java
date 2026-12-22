package hybridcache.sim;

import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;

import java.util.ArrayList;
import java.util.List;

/** Builds the strategy line-up of D9 for a set of memory budgets. */
final class Strategies {
    /** At least 3 values per factor of 10, from 1 to 100,000 requests (D9). */
    static final long[] TTL_SWEEP = {1, 2, 5, 10, 20, 50, 100, 200, 500, 1_000, 2_000, 5_000, 10_000, 20_000, 50_000, 100_000};

    private Strategies() {
    }

    /**
     * No cache; the TTL sweep and clear-all once, under the smallest budget; then delete-affected and repair
     * for each budget. TTL and clear-all store at most one small entry per query, so they stay below every
     * budget; they stop the run if they ever evict (review of Stage A, item 1a).
     */
    static List<Simulation.Entrant> lineUp(SimParams params, Scoring scoring, SearchBackend backend, long[] budgetsBytes) {
        List<Simulation.Entrant> out = new ArrayList<>();
        out.add(new Simulation.Entrant(new NoCache(params, backend), 0));
        long smallest = java.util.Arrays.stream(budgetsBytes).min().orElseThrow();
        for (long ttl : TTL_SWEEP) {
            out.add(new Simulation.Entrant(new TtlCache(params, ttl, backend, smallest, true), smallest, true));
        }
        out.add(new Simulation.Entrant(new ClearAllCache(params, backend, smallest, true), smallest, true));
        for (long budget : budgetsBytes) {
            out.add(new Simulation.Entrant(new DeleteAffectedCache(params, scoring, backend, budget), budget));
            out.add(new Simulation.Entrant(new RepairStrategy(params, scoring, backend, budget), budget));
        }
        return out;
    }

    static long budgetBytes(SimParams params, int fullRepairEntries) {
        return fullRepairEntries * MemoryModel.fullRepairEntry(params.topK(), params.capacityD(), TextAndVectorModel.DIM);
    }
}
