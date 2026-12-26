package hybridcache.sim;

import hybridcache.search.EsciData;
import hybridcache.search.TextAnalysis;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.store.NRTCachingDirectory;

/**
 * The M6 savings runs (D19).
 * <pre>
 * run    --data ../data --out DIR --work DIR --expect-commit C --alpha 0.9 --rate 1 --mix BALANCED --seed 501
 * plan   (prints the arguments of the 40 result runs, one line each)
 * decide --runs DIR --out FILE
 * </pre>
 * A run uses only the fixed copy it is started from: it checks the copy against its manifest first (D19, check f).
 * It exits with 3 if the helper differs from a full search, so that the driver stops every run.
 */
public final class M6Main {
    static final int HELPER_FAILED = 3;

    private M6Main() {
    }

    public static void main(String[] args) throws IOException {
        Map<String, String> o = options(args);
        switch (args.length == 0 ? "" : args[0]) {
            case "run" -> run(args, o);
            case "plan" -> {
                for (M6Cell.Config c : M6Cell.plan()) {
                    System.out.println(String.format(Locale.ROOT, "--alpha %s --rate %d --mix %s --seed %d", c.alpha(), c.rate(), c.mix(),
                            c.seed()));
                }
            }
            case "decide" -> {
                List<DecisionM6.Run> runs = DecisionM6.load(Path.of(required(o, "runs")));
                DecisionM6.Verdict v = DecisionM6.decide(runs, DecisionM6.folderProblems(Path.of(required(o, "runs"))));
                String report = DecisionM6.report(v) + (v.outcome() == DecisionM6.Outcome.NO_VERDICT ? "" : "\nReported beside it (decides nothing):"
                        + DecisionM6.details(runs));
                Files.writeString(Path.of(required(o, "out")), report);
                System.out.print(report);
            }
            default -> {
                System.err.println("usage: run ... | plan | decide --runs DIR --out FILE");
                System.exit(2);
            }
        }
    }

    private static void run(String[] args, Map<String, String> o) throws IOException {
        long started = System.nanoTime();
        String commit = FixedCopy.verify(FixedCopy.home(), required(o, "expect-commit"));
        M6Cell.Config c = M6Cell.Config.of(Double.parseDouble(required(o, "alpha")), Integer.parseInt(required(o, "rate")),
                required(o, "mix"), Long.parseLong(required(o, "seed")));
        Path out = Path.of(required(o, "out"));
        Path runDir = out.resolve(c.runName());
        if (RunStore.isComplete(runDir)) {
            System.out.println("already complete: " + runDir);
            return;
        }
        Files.createDirectories(out);
        Path index = Path.of(required(o, "work")).resolve(c.runName() + "-index");
        deleteIndexFolder(index); // a run that stopped leaves its index behind; it is rebuilt from the start
        Files.createDirectories(index);
        EsciData data = EsciData.load(Path.of(required(o, "data")), new TextAnalysis());
        M6Cell.Output output;
        try (NRTCachingDirectory dir = new NRTCachingDirectory(FSDirectory.open(index), 5.0, 60.0)) {
            output = M6Cell.run(data, c, dir);
        } catch (HelperDifference e) {
            String text = "helper differs from a full search in run " + c.runName() + " (commit " + commit + "): " + e.getMessage() + "\n";
            Files.writeString(out.resolve("HELPER-FAILURE-" + c.runName() + ".txt"), text);
            System.err.print(text);
            System.exit(HELPER_FAILED);
            return;
        }
        deleteIndexFolder(index);
        double seconds = (System.nanoTime() - started) / 1e9;
        String runJson = String.format(Locale.ROOT,
                "{\"args\":\"%s\",\"commit\":\"%s\",\"java\":\"%s\",\"os\":\"%s\",\"cpus\":%d,\"maxHeapMb\":%d,\"finishedAt\":\"%s\","
                        + "\"wallSeconds\":%.1f,\"peakHeapMb\":%d,%s}",
                String.join(" ", args).replace("\"", "'").replace("\\", "/"), commit, System.getProperty("java.version"),
                System.getProperty("os.name") + " " + System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().maxMemory() >> 20, Instant.now(), seconds, peakHeapMb(), output.cellJson());
        RunStore.writeAtomically(runDir, output.results(), runJson);
        System.out.println(String.format(Locale.ROOT, "complete: %s in %.0f s", runDir, seconds));
    }

    /** The sum of the peaks of the heap pools: an upper bound of the heap the run needed (the peaks may differ in time). */
    static long peakHeapMb() {
        long bytes = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null) {
                bytes += pool.getPeakUsage().getUsed();
            }
        }
        return bytes >> 20;
    }

    /** Only the run's own index folder, which this program made. */
    private static void deleteIndexFolder(Path index) throws IOException {
        if (!Files.isDirectory(index)) {
            return;
        }
        if (!index.getFileName().toString().endsWith("-index")) {
            throw new IllegalStateException("refusing to delete " + index);
        }
        try (Stream<Path> files = Files.list(index)) {
            for (Path f : files.toList()) {
                Files.delete(f);
            }
        }
        Files.delete(index);
    }

    static Map<String, String> options(String[] args) {
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
                throw new IllegalArgumentException("expected an option, not " + args[i]);
            }
            o.put(args[i].substring(2), args[i + 1]);
        }
        return o;
    }

    private static String required(Map<String, String> o, String name) {
        String v = o.get(name);
        if (v == null) {
            throw new IllegalArgumentException("missing --" + name);
        }
        return v;
    }
}
