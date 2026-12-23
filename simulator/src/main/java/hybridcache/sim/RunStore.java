package hybridcache.sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Saved runs: one folder per run holding results.jsonl and run.json. A run is written to a temporary folder and
 * renamed when complete, so an interrupted batch leaves no half-written run and can resume (review item 5).
 */
final class RunStore {
    private static final Pattern FIELD = Pattern.compile("\"(\\w+)\":(\"([^\"]*)\"|[^,}]+)");

    private RunStore() {
    }

    /** Folder name of one run, e.g. n10000-a0.9-r1-BALANCED-s3. */
    static String runName(WorkloadConfig c) {
        return String.format(Locale.ROOT, "n%d-a%.1f-r%d-%s-s%d", c.products(), c.zipfAlpha(), c.changesPer1000(),
                c.mix(), c.seed());
    }

    static boolean isComplete(Path runDir) {
        return Files.isRegularFile(runDir.resolve("results.jsonl")) && Files.isRegularFile(runDir.resolve("run.json"));
    }

    /** Writes both files into a temporary sibling folder, then renames it to {@code runDir}. */
    static void writeAtomically(Path runDir, List<String> results, String runJson) throws IOException {
        Path tmp = runDir.resolveSibling(runDir.getFileName() + ".partial");
        if (Files.exists(tmp)) {
            try (Stream<Path> files = Files.list(tmp)) {
                for (Path f : files.toList()) {
                    Files.delete(f);
                }
            }
            Files.delete(tmp);
        }
        Files.createDirectories(tmp);
        Files.write(tmp.resolve("results.jsonl"), results);
        Files.writeString(tmp.resolve("run.json"), runJson + System.lineSeparator());
        Files.move(tmp, runDir, StandardCopyOption.ATOMIC_MOVE);
    }

    static Map<String, String> fields(String jsonLine) {
        Map<String, String> out = new HashMap<>();
        Matcher m = FIELD.matcher(jsonLine);
        while (m.find()) {
            out.put(m.group(1), m.group(3) != null ? m.group(3) : m.group(2).trim());
        }
        return out;
    }

    /** Every complete run folder directly under {@code root}. */
    static List<Decision.Run> load(Path root) throws IOException {
        List<Decision.Run> runs = new ArrayList<>();
        for (Path dir : completeRuns(root)) {
            runs.add(loadRun(dir));
        }
        return runs;
    }

    /** The same for runs of D14, whose rows have more fields. */
    static List<DecisionD14.Run> loadD14(Path root) throws IOException {
        List<DecisionD14.Run> runs = new ArrayList<>();
        for (Path dir : completeRuns(root)) {
            runs.add(d14Run(dir.getFileName().toString(), Files.readString(dir.resolve("run.json")), resultLines(dir)));
        }
        return runs;
    }

    private static List<Path> completeRuns(Path root) throws IOException {
        try (Stream<Path> dirs = Files.list(root)) {
            return dirs.sorted().filter(dir -> Files.isDirectory(dir) && isComplete(dir)).toList();
        }
    }

    private static List<String> resultLines(Path dir) throws IOException {
        List<String> lines = Files.readAllLines(dir.resolve("results.jsonl")).stream().filter(l -> !l.isBlank()).toList();
        if (lines.isEmpty()) {
            throw new IOException("empty results in " + dir);
        }
        return lines;
    }

    static DecisionD14.Run d14Run(String source, String runJson, List<String> lines) {
        Decision.Run base = run(source, fields(runJson).get("commit"), lines);
        List<DecisionD14.Row> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Map<String, String> f = fields(lines.get(i));
            // A run of D9 has no counted sizes. With 0 its rows match no setting of D14, so the decision reports them.
            rows.add(new DecisionD14.Row(base.rows().get(i), Integer.parseInt(f.getOrDefault("vectorDims", "0")),
                    Integer.parseInt(f.getOrDefault("listEntryBytes", "0")), Long.parseLong(f.get("searches_first")),
                    Long.parseLong(f.get("searches_evicted")), Long.parseLong(f.get("searches_invalidated")),
                    Long.parseLong(f.get("searches_refill")), Long.parseLong(f.get("endEntries")),
                    Long.parseLong(f.getOrDefault("endSmallEntries", "0")), Double.parseDouble(f.get("readNanosMean")),
                    Double.parseDouble(f.get("changeNanosMean"))));
        }
        return new DecisionD14.Run(base, rows);
    }

    static Decision.Run loadRun(Path dir) throws IOException {
        String commit = fields(Files.readString(dir.resolve("run.json"))).get("commit");
        return run(dir.getFileName().toString(), commit, resultLines(dir));
    }

    private static Decision.Run run(String source, String commit, List<String> lines) {
        Map<String, String> first = fields(lines.getFirst());
        List<Decision.Row> rows = new ArrayList<>();
        for (String line : lines) {
            Map<String, String> f = fields(line);
            rows.add(new Decision.Row(f.get("strategy"), Long.parseLong(f.get("budgetEntries")),
                    Boolean.parseBoolean(f.getOrDefault("budgetIndependent", "false")), Long.parseLong(f.get("reads")),
                    Long.parseLong(f.get("staleReads")), Long.parseLong(f.get("listSearches"))));
        }
        return new Decision.Run(source, commit, Integer.parseInt(first.get("products")),
                Integer.parseInt(first.get("queries")), Double.parseDouble(first.get("alpha")),
                Integer.parseInt(first.get("rate")), first.get("mix"), Long.parseLong(first.get("seed")),
                Long.parseLong(first.get("warmup")), Long.parseLong(first.get("measured")), rows);
    }
}
