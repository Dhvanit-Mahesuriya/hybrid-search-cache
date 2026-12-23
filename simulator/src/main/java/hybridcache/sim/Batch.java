package hybridcache.sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

/**
 * Runs a planned set of cells in one JVM, one after another, and saves each run in its own folder.
 * A run whose folder is complete is skipped, so an interrupted batch resumes where it stopped (review item 5).
 * With {@code shard i/n}, this process runs only every n-th planned run starting at i (for two processes).
 */
final class Batch {
    static final int[] BUDGET_ENTRIES = {1_500, 500, 5_000};

    private Batch() {
    }

    /** How a planned run is simulated: with the strategies of D9 or of D14. */
    @FunctionalInterface
    interface Runner {
        CellRunner.Output run(WorkloadConfig config, String[] args);
    }

    static CellRunner.Output runD9(WorkloadConfig config, String[] args) {
        return CellRunner.run(config, (int) Decision.WARMUP, (int) Decision.MEASURED, BUDGET_ENTRIES, args);
    }

    static CellRunner.Output runD14(WorkloadConfig config, String[] args) {
        return CellRunner.runD14(config, (int) Decision.WARMUP, (int) Decision.MEASURED, args);
    }

    /** The 80 decision runs of D9: 8 realistic cells x 2 sizes x 5 seeds. */
    static List<WorkloadConfig> decisionPlan() {
        return plan(LongStream.rangeClosed(1, Decision.SEEDS).toArray());
    }

    /** The 80 decision runs of D14: the same cells with seeds 6 to 10. */
    static List<WorkloadConfig> d14Plan() {
        return plan(LongStream.rangeClosed(D14.FIRST_SEED, D14.LAST_SEED).toArray());
    }

    /** The 16 realistic cells of D9 with the given seeds. */
    static List<WorkloadConfig> plan(long[] seeds) {
        List<WorkloadConfig> out = new ArrayList<>();
        for (int n : Decision.SIZES) {
            for (double a : Decision.ALPHAS) {
                for (int r : Decision.RATES) {
                    for (String m : Decision.MIXES) {
                        for (long seed : seeds) {
                            out.add(new WorkloadConfig(n, Decision.QUERIES, a, r, ChangeMix.valueOf(m), seed));
                        }
                    }
                }
            }
        }
        return out;
    }

    static void run(List<WorkloadConfig> plan, Runner runner, Path root, int shard, int shards, boolean allowDirty, String[] args)
            throws IOException {
        String commit = RunEnvironment.commit();
        if (!allowDirty && (commit.endsWith("-dirty") || commit.startsWith("unknown"))) {
            throw new IllegalStateException("refusing to run from an uncommitted version (" + commit
                    + "): the decision would reject these runs. Commit first, or pass --allow-dirty for tests.");
        }
        Files.createDirectories(root);
        for (int i = 0; i < plan.size(); i++) {
            if (i % shards != shard) {
                continue;
            }
            WorkloadConfig config = plan.get(i);
            Path dir = root.resolve(RunStore.runName(config));
            if (RunStore.isComplete(dir)) {
                System.out.println("skip (done): " + dir.getFileName());
                continue;
            }
            System.out.println("run " + (i + 1) + "/" + plan.size() + ": " + dir.getFileName());
            String[] runArgs = java.util.Arrays.copyOf(args, args.length + 1);
            runArgs[args.length] = "run=" + dir.getFileName();
            CellRunner.Output o = runner.run(config, runArgs);
            RunStore.writeAtomically(dir, o.results(), o.runJson());
            System.out.println("done: " + dir.getFileName() + " " + o.runJson());
        }
    }
}
