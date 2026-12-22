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

        String cell = String.format(Locale.ROOT,
                "\"simulated\":true,\"products\":%d,\"queries\":%d,\"alpha\":%s,\"rate\":%d,\"mix\":\"%s\",\"seed\":%d,"
                        + "\"warmup\":%d,\"measured\":%d,\"computedSearches\":%d,\"checkSearches\":%d,",
                config.products(), config.queries(), config.zipfAlpha(), config.changesPer1000(), config.mix(),
                config.seed(), warmup, measured, backend.computedSearches(), backend.checkSearches());
        long oneEntry = Strategies.budgetBytes(params, 1);
        List<String> lines = new ArrayList<>();
        for (StrategyResult r : results) {
            long entries = r.budgetBytes() == 0 ? 0 : Math.round((double) r.budgetBytes() / oneEntry);
            lines.add("{" + cell + "\"budgetEntries\":" + entries + "," + r.toJson().substring(1));
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        return new Output(lines, RunEnvironment.describe(args, seconds));
    }
}
