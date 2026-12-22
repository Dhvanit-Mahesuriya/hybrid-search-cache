package hybridcache.sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Command line for the M2 simulator. All data is simulated.
 *
 * <pre>
 * stats --products 10000,100000 --seed 1 --out runs/m2/stats
 * cell  --products 10000 --alpha 0.9 --rate 10 --mix BALANCED --seed 1
 *       --warmup 20000 --measured 200000 --budgets 1500,500,5000 --out runs/m2/cells/NAME
 * </pre>
 */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            throw new IllegalArgumentException("usage: stats|cell --option value ...");
        }
        Map<String, String> opt = options(Arrays.copyOfRange(args, 1, args.length));
        Path out = Path.of(opt.getOrDefault("out", "runs/m2/scratch"));
        Files.createDirectories(out);
        SimParams params = SimParams.DEFAULT;
        long started = System.nanoTime();
        switch (args[0]) {
            case "stats" -> {
                int[] sizes = Arrays.stream(opt.get("products").split(",")).mapToInt(Integer::parseInt).toArray();
                List<String> lines = WorkloadStats.reportAll(sizes, Long.parseLong(opt.getOrDefault("seed", "1")), params);
                Files.write(out.resolve("stats.jsonl"), lines);
                lines.forEach(System.out::println);
            }
            case "cell" -> runCell(opt, params, out);
            case "batch" -> {
                if (!"decision".equals(opt.get("plan"))) {
                    throw new IllegalArgumentException("--plan decision is the only plan");
                }
                String[] shard = opt.getOrDefault("shard", "0/1").split("/");
                Batch.run(Batch.decisionPlan(), out, Integer.parseInt(shard[0]), Integer.parseInt(shard[1]),
                        "true".equals(opt.get("allow-dirty")), args);
                return;
            }
            case "decide" -> {
                Decision.Outcome o = Decision.decide(RunStore.load(Path.of(opt.get("runs"))));
                String report = Decision.report(o);
                Files.writeString(out.resolve("decision.md"), report);
                System.out.print(report);
                return;
            }
            case "bench" -> {
                String line = BackendBench.run(Integer.parseInt(opt.get("products")),
                        Integer.parseInt(opt.getOrDefault("searches", "2000")), params);
                Files.writeString(out.resolve("bench-" + opt.get("products") + ".json"), line + System.lineSeparator());
                System.out.println(line);
            }
            default -> throw new IllegalArgumentException("unknown command " + args[0]);
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        String env = RunEnvironment.describe(args, seconds);
        Files.writeString(out.resolve("run.json"), env + System.lineSeparator());
        System.out.println(env);
    }

    private static void runCell(Map<String, String> opt, SimParams params, Path out) throws IOException {
        WorkloadConfig config = new WorkloadConfig(
                Integer.parseInt(opt.get("products")),
                Integer.parseInt(opt.getOrDefault("queries", "5000")),
                Double.parseDouble(opt.get("alpha")),
                Integer.parseInt(opt.get("rate")),
                ChangeMix.valueOf(opt.get("mix")),
                Long.parseLong(opt.get("seed")));
        int warmup = Integer.parseInt(opt.getOrDefault("warmup", "20000"));
        int measured = Integer.parseInt(opt.getOrDefault("measured", "200000"));
        int[] budgetEntries = Arrays.stream(opt.getOrDefault("budgets", "1500").split(","))
                .mapToInt(Integer::parseInt).toArray();
        CellRunner.Output o = CellRunner.run(config, warmup, measured, budgetEntries, new String[]{"cell"});
        Files.write(out.resolve("results.jsonl"), o.results());
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> opt = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
                throw new IllegalArgumentException("expected --option, got " + args[i]);
            }
            opt.put(args[i].substring(2), args[i + 1]);
        }
        return opt;
    }
}
