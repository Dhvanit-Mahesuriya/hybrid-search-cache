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
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : dirs.sorted().toList()) {
                if (Files.isDirectory(dir) && isComplete(dir)) {
                    runs.add(loadRun(dir));
                }
            }
        }
        return runs;
    }

    static Decision.Run loadRun(Path dir) throws IOException {
        String commit = fields(Files.readString(dir.resolve("run.json"))).get("commit");
        List<String> lines = Files.readAllLines(dir.resolve("results.jsonl")).stream().filter(l -> !l.isBlank()).toList();
        if (lines.isEmpty()) {
            throw new IOException("empty results in " + dir);
        }
        Map<String, String> first = fields(lines.getFirst());
        List<Decision.Row> rows = new ArrayList<>();
        for (String line : lines) {
            Map<String, String> f = fields(line);
            rows.add(new Decision.Row(f.get("strategy"), Long.parseLong(f.get("budgetEntries")),
                    Boolean.parseBoolean(f.getOrDefault("budgetIndependent", "false")), Long.parseLong(f.get("reads")),
                    Long.parseLong(f.get("staleReads")), Long.parseLong(f.get("listSearches"))));
        }
        return new Decision.Run(dir.getFileName().toString(), commit, Integer.parseInt(first.get("products")),
                Integer.parseInt(first.get("queries")), Double.parseDouble(first.get("alpha")),
                Integer.parseInt(first.get("rate")), first.get("mix"), Long.parseLong(first.get("seed")),
                Long.parseLong(first.get("warmup")), Long.parseLong(first.get("measured")), rows);
    }
}
