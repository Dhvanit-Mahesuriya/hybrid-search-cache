package hybridcache.sim;

import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;

import java.util.ArrayList;
import java.util.List;

/** The settings, strategies and runs of the D14 test. Those of D9 stay in Strategies, Batch and Decision. */
final class D14 {
    /** K = 10, L = 100, R = 10. */
    static final SimParams PARAMS = new SimParams(10, 100, 10, 60);

    /** The budgets, named by how many full entries of D9 (5,280 bytes) they hold. The first one decides. */
    static final int[] BUDGET_ENTRIES = {1_500, 500, 150};

    /** Counted vector size and bytes per list entry: the values that decide, and those of the two extra checks. */
    static final int VECTOR_DIMS = 384;
    static final int LIST_ENTRY_BYTES = 16;
    static final int CHECK_VECTOR_DIMS = 64;
    static final int CHECK_LIST_ENTRY_BYTES = 8;

    static final long FIRST_SEED = 6;
    static final long LAST_SEED = 10;

    /** One row of a run. The counted sizes are 0 for strategies that store neither a query vector nor lists. */
    record Row(Simulation.Entrant entrant, int vectorDims, int listEntryBytes) {
    }

    private D14() {
    }

    /** The budgets are those of D9 in bytes, whatever R is. */
    static long budgetBytes(int budgetEntries) {
        return Strategies.budgetBytes(SimParams.DEFAULT, budgetEntries);
    }

    /** The 37 rows of one run (D15). */
    static List<Row> lineUp(Scoring scoring, SearchBackend backend) {
        List<Row> out = new ArrayList<>();
        out.add(new Row(new Simulation.Entrant(new NoCache(PARAMS, backend), 0), 0, 0));
        long smallest = budgetBytes(BUDGET_ENTRIES[BUDGET_ENTRIES.length - 1]);
        for (long ttl : Strategies.TTL_SWEEP) {
            out.add(new Row(new Simulation.Entrant(new TtlCache(PARAMS, ttl, backend, smallest, true), smallest, true), 0, 0));
        }
        out.add(new Row(new Simulation.Entrant(new ClearAllCache(PARAMS, backend, smallest, true), smallest, true), 0, 0));
        for (int entries : BUDGET_ENTRIES) {
            out.addAll(withVectors(PARAMS, scoring, backend, budgetBytes(entries), VECTOR_DIMS, LIST_ENTRY_BYTES));
        }
        long main = budgetBytes(BUDGET_ENTRIES[0]);
        // Small entries hold no lists, so the 8-byte check cannot change them.
        out.addAll(withVectors(PARAMS, scoring, backend, main, VECTOR_DIMS, CHECK_LIST_ENTRY_BYTES).stream()
                .filter(r -> !r.entrant().strategy().name().equals("small-only")).toList());
        out.addAll(withVectors(PARAMS, scoring, backend, main, CHECK_VECTOR_DIMS, LIST_ENTRY_BYTES));
        return out;
    }

    /** The four strategies that store the query vector, with the same budget and the same counted sizes. */
    static List<Row> withVectors(SimParams params, Scoring scoring, SearchBackend backend, long budgetBytes,
                                 int vectorDims, int listEntryBytes) {
        EntrySize size = MemoryModel.counting(vectorDims, listEntryBytes);
        List<Row> out = new ArrayList<>();
        for (Strategy strategy : List.of(
                new DeleteAffectedCache(params, scoring, backend, budgetBytes, size),
                new ShrinkCache(params, scoring, backend, budgetBytes, size),
                new RepairStrategy("full-only", params, scoring, backend, budgetBytes, size),
                new SmallOnlyCache(params, scoring, backend, budgetBytes, size))) {
            out.add(new Row(new Simulation.Entrant(strategy, budgetBytes), vectorDims, listEntryBytes));
        }
        return out;
    }
}
