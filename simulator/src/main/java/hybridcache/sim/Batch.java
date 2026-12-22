package hybridcache.sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs a planned set of cells in one JVM, one after another, and saves each run in its own folder.
 * A run whose folder is complete is skipped, so an interrupted batch resumes where it stopped (review item 5).
 * With {@code shard i/n}, this process runs only every n-th planned run starting at i (for two processes).
 */
final class Batch {
    static final int[] BUDGET_ENTRIES = {1_500, 500, 5_000};

    private Batch() {
    }

    /** The 80 decision runs of D9: 8 realistic cells x 2 sizes x 5 seeds. */
    static List<WorkloadConfig> decisionPlan() {
        List<WorkloadConfig> out = new ArrayList<>();
        for (int n : Decision.SIZES) {
            for (double a : Decision.ALPHAS) {
                for (int r : Decision.RATES) {
                    for (String m : Decision.MIXES) {
                        for (long seed = 1; seed <= Decision.SEEDS; seed++) {
                            out.add(new WorkloadConfig(n, Decision.QUERIES, a, r, ChangeMix.valueOf(m), seed));
                        }
                    }
                }
            }
        }
        return out;
    }

    static void run(List<WorkloadConfig> plan, Path root, int shard, int shards, boolean allowDirty, String[] args)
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
            CellRunner.Output o = CellRunner.run(config, (int) Decision.WARMUP, (int) Decision.MEASURED, BUDGET_ENTRIES,
                    runArgs);
            RunStore.writeAtomically(dir, o.results(), o.runJson());
            System.out.println("done: " + dir.getFileName() + " " + o.runJson());
        }
    }
}
