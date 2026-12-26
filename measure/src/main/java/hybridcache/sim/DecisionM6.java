package hybridcache.sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The outcome of the M6 savings runs by the rules of D19, section 1, written and tested before any result existed.
 *
 * <p>Per cell, medians over the 5 seeds. A TTL value qualifies if its median stale rate is at most 1%; the best TTL is
 * the qualifying one with the fewest median list-searches (on a tie, the smaller TTL); if none qualifies, C1 compares
 * with no cache. Small entries only and delete-affected get the epoch addition 2 × E × r / 10,000 list-searches per
 * 1,000 requests (E: entries at the end, r: changes per 1,000 requests). C1: small-only ≤ 0.70 × best TTL. C2:
 * small-only ≤ 0.70 × delete-affected. A cell wins if both hold; equality meets a limit. The outcome: at least 4 of the
 * 8 cells, HOLDS; 1 to 3, NARROWED; none, WITHDRAWN. All comparisons are exact: list-searches are scaled by 10^7, so
 * the addition 2·E·r·measured / 10^7 becomes the whole number 2·E·r·measured.
 */
final class DecisionM6 {
    static final long SCALE = 10_000_000L;
    static final int SEEDS = M6Cell.SEEDS.length;
    static final int CELLS = 8;

    /** One strategy row of a run; {@code fields} holds every field of the line, for the report. */
    record Row(String strategy, long reads, long staleReads, long listSearches, long endEntries, Map<String, String> fields) {
        Row(String strategy, long reads, long staleReads, long listSearches, long endEntries) {
            this(strategy, reads, staleReads, listSearches, endEntries, Map.of());
        }

        long get(String field) {
            return parse(fields.get(field));
        }
    }

    /** One run: its cell fields and its rows by strategy name. */
    record Run(String source, String commit, Map<String, String> cell, Map<String, Row> rows) {
        String cellKey() {
            return "alpha " + cell.get("alpha") + ", rate " + cell.get("rate") + ", " + cell.get("mix");
        }

        long seed() {
            return Long.parseLong(cell.get("seed"));
        }

        int rate() {
            return Integer.parseInt(cell.get("rate"));
        }

        long measured() {
            return Long.parseLong(cell.get("measured"));
        }
    }

    enum Outcome { HOLDS, NARROWED, WITHDRAWN, NO_VERDICT }

    record CellResult(String cell, String bestTtl, long bestTtlMedianStale, long noCache, long bestTtlSearches, long deleteAffected,
                      long smallOnly, long deleteAffectedPlain, long smallOnlyPlain, boolean c1, boolean c2, boolean c1Plain,
                      boolean c2Plain, long measured) {
        boolean wins() {
            return c1 && c2;
        }

        boolean winsPlain() {
            return c1Plain && c2Plain;
        }

        /** A scaled median as list-searches per 1,000 requests. */
        double per1000(long scaled) {
            return scaled / (double) SCALE / (measured / 1000.0);
        }
    }

    record Verdict(Outcome outcome, List<String> problems, List<CellResult> cells, int winning, int winningPlain) {
    }

    private DecisionM6() {
    }

    static final List<String> EXACT = List.of("no-cache", "delete-affected", "small-only");

    static List<String> expectedStrategies() {
        List<String> names = new ArrayList<>();
        names.add("no-cache");
        for (long ttl : Strategies.TTL_SWEEP) {
            names.add("ttl-" + ttl);
        }
        names.add("delete-affected");
        names.add("small-only");
        return names;
    }

    static Verdict decide(List<Run> runs) {
        return decide(runs, List.of());
    }

    /** {@code folderProblems}: see {@link #folderProblems}; any of them is a reason for "no verdict". */
    static Verdict decide(List<Run> runs, List<String> folderProblems) {
        List<String> problems = new ArrayList<>(folderProblems);
        problems.addAll(check(runs));
        if (!problems.isEmpty()) {
            return new Verdict(Outcome.NO_VERDICT, problems, List.of(), 0, 0);
        }
        Map<String, List<Run>> byCell = new TreeMap<>();
        for (Run r : runs) {
            byCell.computeIfAbsent(r.cellKey(), k -> new ArrayList<>()).add(r);
        }
        List<CellResult> cells = new ArrayList<>();
        for (Map.Entry<String, List<Run>> e : byCell.entrySet()) {
            cells.add(cell(e.getKey(), e.getValue()));
        }
        int winning = (int) cells.stream().filter(CellResult::wins).count();
        int winningPlain = (int) cells.stream().filter(CellResult::winsPlain).count();
        Outcome outcome = winning >= 4 ? Outcome.HOLDS : winning >= 1 ? Outcome.NARROWED : Outcome.WITHDRAWN;
        return new Verdict(outcome, List.of(), cells, winning, winningPlain);
    }

    /** The reasons for "no verdict": the data would not be what D19 describes. */
    static List<String> check(List<Run> runs) {
        List<String> problems = new ArrayList<>();
        if (runs.size() != CELLS * SEEDS) {
            problems.add(runs.size() + " runs, not " + CELLS * SEEDS);
        }
        Set<String> seen = new HashSet<>();
        Set<String> cells = new HashSet<>();
        Set<String> commits = new HashSet<>();
        long expectedChecks = expectedCheckedReads();
        for (Run r : runs) {
            commits.add(r.commit());
            cells.add(r.cellKey());
            // After the attack at the end of M6: the cell's alpha, rate and mix must be those of D19, and a duplicate is
            // found by the values, not by how they are written.
            String key = d19Key(r);
            if (key == null) {
                problems.add(r.source() + ": alpha " + r.cell().get("alpha") + ", rate " + r.cell().get("rate") + ", mix "
                        + r.cell().get("mix") + ", seed " + r.cell().get("seed") + " is not a cell and result seed of D19");
                continue;
            }
            if (!seen.add(key)) {
                problems.add("duplicate run: " + key);
            }
            if (r.commit() == null || r.commit().endsWith("-dirty") || r.commit().startsWith("unknown")) {
                problems.add(r.source() + ": not from a committed version (" + r.commit() + ")");
            }
            Map<String, String> c = r.cell();
            requireField(problems, r, "products", M6Cell.PRODUCTS);
            requireField(problems, r, "queries", 5_000);
            requireField(problems, r, "warmup", M6Cell.WARMUP);
            requireField(problems, r, "measured", M6Cell.MEASURED);
            requireField(problems, r, "epochChanges", M6Cell.EPOCH_CHANGES);
            if (!String.valueOf(c.get("epochAtStart")).equals(c.get("epochAtEnd"))) {
                problems.add(r.source() + ": an epoch ended inside the run");
            }
            // After the attack: exactly the checks of D19 (every read of the first 2,000 measured reads and every 100th
            // read), so a run without the first 2,000 checks (2,200 checks) cannot pass.
            if (parse(c.get("checkedReads")) != expectedChecks) {
                problems.add(r.source() + ": the helper was checked at " + c.get("checkedReads") + " reads, not " + expectedChecks);
            }
            if (!r.rows().keySet().equals(new HashSet<>(expectedStrategies())) || r.rows().size() != expectedStrategies().size()) {
                problems.add(r.source() + ": strategies " + r.rows().keySet() + " are not those of D19");
                continue;
            }
            for (Row row : r.rows().values()) {
                if (row.reads() != r.measured()) {
                    problems.add(r.source() + ", " + row.strategy() + ": " + row.reads() + " reads, not " + r.measured());
                }
            }
            for (String exact : EXACT) {
                if (r.rows().get(exact).staleReads() != 0) {
                    problems.add(r.source() + ": the exact strategy " + exact + " returned " + r.rows().get(exact).staleReads()
                            + " stale answers");
                }
            }
        }
        if (commits.size() > 1) {
            problems.add("runs from different commits: " + commits);
        }
        if (runs.size() == CELLS * SEEDS && cells.size() != CELLS) {
            problems.add(cells.size() + " cells, not " + CELLS);
        }
        for (String cell : cells) {
            long n = runs.stream().filter(r -> r.cellKey().equals(cell)).count();
            if (n != SEEDS) {
                problems.add(cell + ": " + n + " seeds, not " + SEEDS);
            }
        }
        return problems;
    }

    /** The run's cell and seed as values, or null if one is missing, not a number, or not of D19. */
    static String d19Key(Run r) {
        Map<String, String> c = r.cell();
        try {
            double alpha = Double.parseDouble(c.get("alpha"));
            int rate = Integer.parseInt(c.get("rate"));
            String mix = c.get("mix");
            long seed = Long.parseLong(c.get("seed"));
            boolean ok = Arrays.stream(M6Cell.ALPHAS).anyMatch(a -> a == alpha) && Arrays.stream(M6Cell.RATES).anyMatch(x -> x == rate)
                    && Arrays.asList(M6Cell.MIXES).contains(mix) && Arrays.stream(M6Cell.SEEDS).anyMatch(x -> x == seed);
            return ok ? "alpha " + alpha + ", rate " + rate + ", " + mix + ", seed " + seed : null;
        } catch (NumberFormatException | NullPointerException e) {
            return null;
        }
    }

    /** The reads the helper is checked at in a run of D19, counted read by read as M6Simulation checks them. */
    static long expectedCheckedReads() {
        long n = 0;
        for (long read = 0; read < M6Cell.WARMUP + M6Cell.MEASURED; read++) {
            boolean measuring = read >= M6Cell.WARMUP;
            if ((measuring && read - M6Cell.WARMUP < M6Cell.CHECK_ALL_FIRST) || (read + 1) % M6Cell.CHECK_EVERY == 0) {
                n++;
            }
        }
        return n;
    }

    /** A helper failure leaves a file in the runs folder (M6Main); with one, no verdict, even if its run is missing. */
    static List<String> folderProblems(Path root) throws IOException {
        List<String> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(root)) {
            for (Path f : files.sorted().toList()) {
                if (f.getFileName().toString().startsWith("HELPER-FAILURE")) {
                    out.add("helper failure: " + f.getFileName());
                }
            }
        }
        return out;
    }

    private static void requireField(List<String> problems, Run r, String name, long expected) {
        if (parse(r.cell().get(name)) != expected) {
            problems.add(r.source() + ": " + name + " is " + r.cell().get(name) + ", not " + expected);
        }
    }

    private static long parse(String value) {
        try {
            return value == null ? Long.MIN_VALUE : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return Long.MIN_VALUE;
        }
    }

    static CellResult cell(String cell, List<Run> runs) {
        long measured = runs.getFirst().measured();
        // TTL: median stale reads (all runs have the same number of reads) and median searches.
        String bestTtl = null;
        long bestSearches = 0;
        long bestStale = 0;
        for (long ttl : Strategies.TTL_SWEEP) {
            String name = "ttl-" + ttl;
            long stale = median(runs.stream().mapToLong(r -> r.rows().get(name).staleReads()).toArray());
            long searches = median(runs.stream().mapToLong(r -> SCALE * r.rows().get(name).listSearches()).toArray());
            boolean qualifies = 100 * stale <= measured; // median stale rate at most 1%
            if (qualifies && (bestTtl == null || searches < bestSearches)) { // the sweep is in increasing order: a tie keeps the smaller
                bestTtl = name;
                bestSearches = searches;
                bestStale = stale;
            }
        }
        long noCache = median(runs.stream().mapToLong(r -> SCALE * r.rows().get("no-cache").listSearches()).toArray());
        long against = bestTtl == null ? noCache : bestSearches;
        long deleteAffected = median(runs.stream().mapToLong(r -> withEpochs(r, "delete-affected")).toArray());
        long smallOnly = median(runs.stream().mapToLong(r -> withEpochs(r, "small-only")).toArray());
        long deleteAffectedPlain = median(runs.stream().mapToLong(r -> SCALE * r.rows().get("delete-affected").listSearches()).toArray());
        long smallOnlyPlain = median(runs.stream().mapToLong(r -> SCALE * r.rows().get("small-only").listSearches()).toArray());
        boolean c1 = 10 * smallOnly <= 7 * against;
        boolean c2 = 10 * smallOnly <= 7 * deleteAffected;
        boolean c1Plain = 10 * smallOnlyPlain <= 7 * against;
        boolean c2Plain = 10 * smallOnlyPlain <= 7 * deleteAffectedPlain;
        return new CellResult(cell, bestTtl == null ? "none (no-cache)" : bestTtl, bestStale, noCache, against, deleteAffected, smallOnly,
                deleteAffectedPlain, smallOnlyPlain, c1, c2, c1Plain, c2Plain, measured);
    }

    /** Scaled list-searches with the epoch addition: SCALE × searches + 2 × E × r × measured. */
    static long withEpochs(Run r, String strategy) {
        Row row = r.rows().get(strategy);
        return Math.addExact(Math.multiplyExact(SCALE, row.listSearches()),
                Math.multiplyExact(Math.multiplyExact(2L * row.endEntries(), r.rate()), r.measured()));
    }

    static long median(long[] values) {
        if (values.length != SEEDS) {
            throw new IllegalArgumentException(values.length + " values, not " + SEEDS);
        }
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[SEEDS / 2];
    }

    // ---- Reading the run folders and writing the report ----

    static List<Run> load(Path root) throws IOException {
        List<Run> runs = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : dirs.sorted().toList()) {
                if (!Files.isDirectory(dir) || !RunStore.isComplete(dir)) {
                    continue;
                }
                Map<String, String> runJson = RunStore.fields(Files.readString(dir.resolve("run.json")));
                String commit = runJson.get("commit");
                Map<String, String> cell = null;
                Map<String, Row> rows = new LinkedHashMap<>();
                for (String line : Files.readAllLines(dir.resolve("results.jsonl"))) {
                    if (line.isBlank()) {
                        continue;
                    }
                    Map<String, String> f = RunStore.fields(line);
                    cell = cell == null ? f : cell;
                    Row row = new Row(f.get("strategy"), parse(f.get("reads")), parse(f.get("staleReads")), parse(f.get("listSearches")),
                            parse(f.get("endEntries")), f);
                    if (rows.put(row.strategy(), row) != null) {
                        rows.put(row.strategy() + " (twice)", row);
                    }
                }
                Map<String, String> fields = new HashMap<>(runJson); // the times of the run, for the report only
                if (cell != null) {
                    fields.putAll(cell);
                }
                runs.add(new Run(dir.getFileName().toString(), commit, fields, rows));
            }
        }
        return runs;
    }

    /**
     * The numbers D19 reports beside the outcome (section 1, "Reported beside it", and section 2). They decide nothing.
     * Per cell and strategy over the 5 seeds: the median and min to max of list-searches per 1,000 requests, the median
     * stale rate, hits, searches by cause, entries at the end; for the exact caches the short shares; per run its time.
     */
    static String details(List<Run> runs) {
        StringBuilder out = new StringBuilder();
        Map<String, List<Run>> byCell = new TreeMap<>();
        for (Run r : runs) {
            byCell.computeIfAbsent(r.cellKey(), k -> new ArrayList<>()).add(r);
        }
        String[] causes = {"first", "evicted", "expired", "invalidated"};
        for (Map.Entry<String, List<Run>> e : byCell.entrySet()) {
            List<Run> cell = e.getValue();
            out.append("\n").append(e.getKey()).append(String.format(Locale.ROOT, " (%d seeds; short queries at the start: %s; "
                    + "filtered queries with a short text list: %s of %s)%n", cell.size(), range(cell, r -> parse(r.cell().get("shortQueriesAtStart"))),
                    range(cell, r -> parse(r.cell().get("shortFilteredTextAtStart"))), range(cell, r -> parse(r.cell().get("filteredQueries")))));
            out.append("  strategy: list-searches per 1,000 requests median [min-max]; stale % median; hits per 1,000 median; "
                    + "searches by cause (median); entries at the end (median)\n");
            for (String name : cell.getFirst().rows().keySet()) {
                if (!cell.stream().allMatch(r -> r.rows().containsKey(name))) {
                    continue;
                }
                long[] per = cell.stream().mapToLong(r -> r.rows().get(name).listSearches()).toArray();
                long measured = cell.getFirst().measured();
                StringBuilder c = new StringBuilder();
                for (String cause : causes) {
                    c.append(cause).append(' ').append(medianOf(cell, r -> r.rows().get(name).get("searches_" + cause))).append(' ');
                }
                out.append(String.format(Locale.ROOT, "  %s: %.3f [%.3f-%.3f]; %.4f%%; %.1f; %s; %d%n", name,
                        medianOf(cell, r -> r.rows().get(name).listSearches()) * 1000.0 / measured,
                        Arrays.stream(per).min().orElse(0) * 1000.0 / measured, Arrays.stream(per).max().orElse(0) * 1000.0 / measured,
                        medianOf(cell, r -> r.rows().get(name).staleReads()) * 100.0 / measured,
                        medianOf(cell, r -> r.rows().get(name).get("hits")) * 1000.0 / measured, c.toString().trim(),
                        medianOf(cell, r -> r.rows().get(name).endEntries())));
            }
            for (String name : List.of("delete-affected", "small-only")) {
                if (!cell.stream().allMatch(r -> r.rows().containsKey(name))) {
                    continue;
                }
                out.append(String.format(Locale.ROOT, "  %s, short queries (median share): reads %.1f%%, list-searches %.1f%%, "
                                + "searches caused by a change %.1f%%%n", name,
                        medianShare(cell, r -> r.rows().get(name).get("shortReads"), r -> r.rows().get(name).reads()),
                        medianShare(cell, r -> r.rows().get(name).get("shortSearches"), r -> r.rows().get(name).listSearches()),
                        medianShare(cell, r -> r.rows().get(name).get("shortInvalidated"), r -> r.rows().get(name).get("searches_invalidated"))));
            }
            for (Run r : cell) {
                out.append(String.format(Locale.ROOT, "  seed %d: %s s, %s changes%n", r.seed(), r.cell().get("runSeconds"),
                        r.cell().get("changesInRun")));
            }
        }
        return out.toString();
    }

    private static long medianOf(List<Run> runs, java.util.function.ToLongFunction<Run> f) {
        long[] v = runs.stream().mapToLong(f).toArray();
        Arrays.sort(v);
        return v.length == 0 ? 0 : v[v.length / 2];
    }

    private static double medianShare(List<Run> runs, java.util.function.ToLongFunction<Run> part, java.util.function.ToLongFunction<Run> whole) {
        double[] v = runs.stream().mapToDouble(r -> whole.applyAsLong(r) == 0 ? 0 : 100.0 * part.applyAsLong(r) / whole.applyAsLong(r)).sorted()
                .toArray();
        return v.length == 0 ? 0 : v[v.length / 2];
    }

    private static String range(List<Run> runs, java.util.function.ToLongFunction<Run> f) {
        long min = runs.stream().mapToLong(f).min().orElse(0);
        long max = runs.stream().mapToLong(f).max().orElse(0);
        return min == max ? String.valueOf(min) : min + " to " + max;
    }

    static String report(Verdict v) {
        StringBuilder out = new StringBuilder();
        out.append("M6 savings (D19, section 1). Real ESCI products and queries; simulated prices, popularity, traffic and changes.\n");
        out.append("Outcome: ").append(v.outcome()).append('\n');
        if (v.outcome() == Outcome.NO_VERDICT) {
            v.problems().forEach(p -> out.append("  problem: ").append(p).append('\n'));
            return out.toString();
        }
        out.append(String.format(Locale.ROOT, "Winning cells: %d of %d with the epoch addition (decides); %d of %d without it.%n",
                v.winning(), CELLS, v.winningPlain(), CELLS));
        out.append("List-searches per 1,000 requests, medians of 5 seeds; small-only and delete-affected with the epoch addition, "
                + "without it in brackets.\n");
        for (CellResult c : v.cells()) {
            out.append(String.format(Locale.ROOT,
                    "%s: no cache %.3f; best TTL %s %.3f (median stale reads %d); delete-affected %.3f (%.3f); small-only %.3f (%.3f); "
                            + "C1 %s (%s), C2 %s (%s)%n",
                    c.cell(), c.per1000(c.noCache()), c.bestTtl(), c.per1000(c.bestTtlSearches()), c.bestTtlMedianStale(),
                    c.per1000(c.deleteAffected()), c.per1000(c.deleteAffectedPlain()), c.per1000(c.smallOnly()),
                    c.per1000(c.smallOnlyPlain()), c.c1(), c.c1Plain(), c.c2(), c.c2Plain()));
        }
        return out.toString();
    }
}
