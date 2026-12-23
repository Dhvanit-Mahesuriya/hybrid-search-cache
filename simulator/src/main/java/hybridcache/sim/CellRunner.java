package hybridcache.sim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Runs one cell (one workload, one seed) with the full strategy line-up and formats its output. */
final class CellRunner {
    record Output(List<String> results, String runJson) {
    }

    private CellRunner() {
    }

    static Output run(WorkloadConfig config, int warmup, int measured, int[] budgetEntries, String[] args) {
        long started = System.nanoTime();
        SimParams params = SimParams.DEFAULT;
        long[] budgets = Arrays.stream(budgetEntries).mapToLong(b -> Strategies.budgetBytes(params, b)).toArray();
        Workload workload = new Workload(config);
        Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
        SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), params.capacityD() + 1);
        List<Simulation.Entrant> lineUp = Strategies.lineUp(params, scoring, backend, budgets);
        List<StrategyResult> results = Simulation.run(backend, params, lineUp, workload.events(warmup + measured), warmup);

        String cell = cellFields(config, warmup, measured, backend);
        List<String> lines = new ArrayList<>();
        for (StrategyResult r : results) {
            lines.add("{" + cell + "\"budgetEntries\":" + budgetEntries(r) + "," + r.toJson().substring(1));
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        return new Output(lines, RunEnvironment.describe(args, seconds));
    }

    /** The same for the 37 rows of D14. Each row also says what was counted and how many entries were small. */
    static Output runD14(WorkloadConfig config, int warmup, int measured, String[] args) {
        long started = System.nanoTime();
        SimParams params = D14.PARAMS;
        Workload workload = new Workload(config);
        Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
        SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), params.capacityD() + 1);
        List<D14.Row> rows = D14.lineUp(scoring, backend);
        List<StrategyResult> results = Simulation.run(backend, params, rows.stream().map(D14.Row::entrant).toList(),
                workload.events(warmup + measured), warmup);

        String cell = cellFields(config, warmup, measured, backend);
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            D14.Row row = rows.get(i);
            StrategyResult r = results.get(i);
            lines.add("{" + cell + "\"budgetEntries\":" + budgetEntries(r) + ",\"vectorDims\":" + row.vectorDims()
                    + ",\"listEntryBytes\":" + row.listEntryBytes() + ",\"endSmallEntries\":"
                    + row.entrant().strategy().smallEntries() + "," + r.toJson().substring(1));
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        return new Output(lines, RunEnvironment.describe(args, seconds));
    }

    private static String cellFields(WorkloadConfig config, int warmup, int measured, SimBackend backend) {
        return String.format(Locale.ROOT,
                "\"simulated\":true,\"products\":%d,\"queries\":%d,\"alpha\":%s,\"rate\":%d,\"mix\":\"%s\",\"seed\":%d,"
                        + "\"warmup\":%d,\"measured\":%d,\"computedSearches\":%d,\"checkSearches\":%d,",
                config.products(), config.queries(), config.zipfAlpha(), config.changesPer1000(), config.mix(),
                config.seed(), warmup, measured, backend.computedSearches(), backend.checkSearches());
    }

    /** The budget as a number of full D9 entries (5,280 bytes); D14 uses the same names for its budgets. */
    private static long budgetEntries(StrategyResult r) {
        long oneEntry = Strategies.budgetBytes(SimParams.DEFAULT, 1);
        return r.budgetBytes() == 0 ? 0 : Math.round((double) r.budgetBytes() / oneEntry);
    }
}
