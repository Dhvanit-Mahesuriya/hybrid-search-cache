package hybridcache.sim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The go or no-go decision of D9, as clarified on 2026-12-22 after the Stage A review.
 *
 * <ul>
 *   <li>Medians over the 5 seeds. A TTL value qualifies if its median stale rate is at most 1%. The best TTL is
 *       the qualifying one with the lowest median list-searches (ties: the smaller TTL). If none qualifies,
 *       C1 compares with no cache.</li>
 *   <li>C1: median repair searches &lt;= 0.70 x the best TTL's. C2: median repair searches &lt;= 0.70 x
 *       delete-affected's. Repair and delete-affected at the main budget. A cell wins if C1 and C2 hold.</li>
 *   <li>0 winning cells at either size: no-go. Otherwise 1 to 3 at either size: stop and discuss. Otherwise go.</li>
 *   <li>No verdict if any of the 80 runs is missing or duplicated, if the runs come from different commits or an
 *       uncommitted version, if a run has other settings than D9, or if an exact strategy returned a stale result.</li>
 * </ul>
 * All comparisons are exact integer arithmetic, so values exactly at the 1% and 30% limits are decided correctly.
 */
final class Decision {
    static final int[] SIZES = {10_000, 100_000};
    static final double[] ALPHAS = {0.9, 1.2};
    static final int[] RATES = {1, 10};
    static final String[] MIXES = {"BALANCED", "PRICE_HEAVY"};
    static final int SEEDS = 5;
    static final int MAIN_BUDGET_ENTRIES = 1_500;
    static final long WARMUP = 20_000;
    static final long MEASURED = 200_000;
    static final int QUERIES = 5_000;

    enum Verdict { GO, DISCUSS, NO_GO, NO_VERDICT }

    /** The fields of one strategy row that the decision uses. */
    record Row(String strategy, long budgetEntries, boolean budgetIndependent, long reads, long staleReads,
               long listSearches) {
    }

    /** One saved run. */
    record Run(String source, String commit, int products, int queries, double alpha, int rate, String mix, long seed,
               long warmup, long measured, List<Row> rows) {
        String cellKey() {
            return cellKey(products, alpha, rate, mix);
        }

        static String cellKey(int products, double alpha, int rate, String mix) {
            return String.format(Locale.ROOT, "n=%d a=%.1f rate=%d %s", products, alpha, rate, mix);
        }
    }

    record CellResult(String cell, int products, String bestTtl, long baselineSearches, long deleteAffectedSearches,
                      long repairSearches, boolean c1, boolean c2) {
        boolean wins() {
            return c1 && c2;
        }
    }

    record Outcome(Verdict verdict, List<String> problems, List<CellResult> cells, Map<Integer, Integer> winsBySize,
                   String commit) {
    }

    private Decision() {
    }

    static List<String> decisionCells() {
        List<String> out = new ArrayList<>();
        for (int n : SIZES) {
            for (double a : ALPHAS) {
                for (int r : RATES) {
                    for (String m : MIXES) {
                        out.add(Run.cellKey(n, a, r, m));
                    }
                }
            }
        }
        return out;
    }

    static Outcome decide(List<Run> runs) {
        List<String> problems = new ArrayList<>();
        Map<String, Map<Long, List<Run>>> byCell = new LinkedHashMap<>();
        List<String> cells = decisionCells();
        for (String c : cells) {
            byCell.put(c, new TreeMap<>());
        }
        for (Run run : runs) {
            Map<Long, List<Run>> seeds = byCell.get(run.cellKey());
            if (seeds != null) { // runs of other cells (stress tests) are not part of the decision
                seeds.computeIfAbsent(run.seed(), s -> new ArrayList<>()).add(run);
            }
        }
        List<Run> used = new ArrayList<>();
        for (Map.Entry<String, Map<Long, List<Run>>> cell : byCell.entrySet()) {
            for (long seed = 1; seed <= SEEDS; seed++) {
                List<Run> found = cell.getValue().getOrDefault(seed, List.of());
                if (found.isEmpty()) {
                    problems.add("missing run: " + cell.getKey() + " seed " + seed);
                } else if (found.size() > 1) {
                    problems.add("duplicated run: " + cell.getKey() + " seed " + seed + " " + sources(found));
                } else {
                    used.add(found.getFirst());
                }
            }
            for (long seed : cell.getValue().keySet()) {
                if (seed < 1 || seed > SEEDS) {
                    problems.add("unexpected seed " + seed + " in " + cell.getKey());
                }
            }
        }
        String commit = checkVersions(used, problems);
        for (Run run : used) {
            checkSettings(run, problems);
        }
        if (!problems.isEmpty()) {
            return new Outcome(Verdict.NO_VERDICT, problems, List.of(), Map.of(), commit);
        }

        List<CellResult> results = new ArrayList<>();
        Map<Integer, Integer> wins = new TreeMap<>();
        for (int n : SIZES) {
            wins.put(n, 0);
        }
        for (String cell : cells) {
            List<Run> seeds = new ArrayList<>();
            byCell.get(cell).values().forEach(l -> seeds.add(l.getFirst()));
            CellResult r = evaluate(cell, seeds, problems);
            if (r == null) {
                continue;
            }
            results.add(r);
            if (r.wins()) {
                wins.merge(r.products(), 1, Integer::sum);
            }
        }
        if (!problems.isEmpty()) {
            return new Outcome(Verdict.NO_VERDICT, problems, results, wins, commit);
        }
        Verdict v;
        if (wins.values().stream().anyMatch(w -> w == 0)) {
            v = Verdict.NO_GO;
        } else if (wins.values().stream().anyMatch(w -> w <= 3)) {
            v = Verdict.DISCUSS;
        } else {
            v = Verdict.GO;
        }
        return new Outcome(v, List.of(), results, wins, commit);
    }

    private static String checkVersions(List<Run> used, List<String> problems) {
        Map<String, List<String>> byCommit = new TreeMap<>();
        for (Run run : used) {
            byCommit.computeIfAbsent(run.commit(), c -> new ArrayList<>()).add(run.source());
            if (run.commit() == null || run.commit().endsWith("-dirty") || run.commit().startsWith("unknown")) {
                problems.add("run from an uncommitted or unknown version (" + run.commit() + "): " + run.source());
            }
        }
        if (byCommit.size() > 1) {
            problems.add("runs from different versions: " + byCommit.keySet());
        }
        return byCommit.size() == 1 ? byCommit.keySet().iterator().next() : null;
    }

    private static void checkSettings(Run run, List<String> problems) {
        if (run.warmup() != WARMUP || run.measured() != MEASURED || run.queries() != QUERIES) {
            problems.add(String.format(Locale.ROOT, "run with other settings than D9 (warmup %d, measured %d, queries %d): %s",
                    run.warmup(), run.measured(), run.queries(), run.source()));
        }
        for (Row row : run.rows()) {
            boolean exact = row.strategy().equals("no-cache") || row.strategy().equals("clear-all")
                    || row.strategy().equals("delete-affected") || row.strategy().equals("repair");
            if (exact && row.staleReads() != 0) {
                problems.add(row.strategy() + " returned stale results (a simulator bug): " + run.source());
            }
        }
    }

    private static CellResult evaluate(String cell, List<Run> seeds, List<String> problems) {
        int products = seeds.getFirst().products();
        // TTL: median stale rate (exact fractions) and median searches per value.
        String bestTtl = null;
        long bestTtlSearches = Long.MAX_VALUE;
        long bestT = Long.MAX_VALUE;
        for (long t : Strategies.TTL_SWEEP) {
            List<Row> rows = rowsFor(seeds, "ttl-" + t, -1, problems, cell);
            if (rows == null) {
                return null;
            }
            Row medianStale = medianBy(rows, Decision::compareStaleRate);
            boolean qualifies = medianStale.staleReads() * 100 <= medianStale.reads();
            long searches = medianSearches(rows);
            if (qualifies && (searches < bestTtlSearches || (searches == bestTtlSearches && t < bestT))) {
                bestTtl = "ttl-" + t;
                bestTtlSearches = searches;
                bestT = t;
            }
        }
        long baseline;
        if (bestTtl != null) {
            baseline = bestTtlSearches;
        } else {
            List<Row> noCache = rowsFor(seeds, "no-cache", -1, problems, cell);
            if (noCache == null) {
                return null;
            }
            baseline = medianSearches(noCache);
            bestTtl = "none qualifies: no-cache";
        }
        List<Row> da = rowsFor(seeds, "delete-affected", MAIN_BUDGET_ENTRIES, problems, cell);
        List<Row> repair = rowsFor(seeds, "repair", MAIN_BUDGET_ENTRIES, problems, cell);
        if (da == null || repair == null) {
            return null;
        }
        long daSearches = medianSearches(da);
        long repairSearches = medianSearches(repair);
        boolean c1 = 10 * repairSearches <= 7 * baseline;
        boolean c2 = 10 * repairSearches <= 7 * daSearches;
        return new CellResult(cell, products, bestTtl, baseline, daSearches, repairSearches, c1, c2);
    }

    /** The row of each seed for a strategy; budget -1 means a budget-independent or unbudgeted row. */
    private static List<Row> rowsFor(List<Run> seeds, String strategy, long budgetEntries, List<String> problems,
                                     String cell) {
        List<Row> out = new ArrayList<>();
        for (Run run : seeds) {
            List<Row> match = run.rows().stream().filter(r -> r.strategy().equals(strategy)
                    && (budgetEntries < 0 || r.budgetEntries() == budgetEntries)).toList();
            if (match.size() != 1) {
                problems.add(match.size() + " rows for " + strategy + (budgetEntries < 0 ? "" : " at budget " + budgetEntries)
                        + " in " + run.source() + " (" + cell + ")");
                return null;
            }
            out.add(match.getFirst());
        }
        return out;
    }

    static int compareStaleRate(Row a, Row b) {
        return Long.compare(a.staleReads() * b.reads(), b.staleReads() * a.reads());
    }

    /** The middle element of an odd number of rows, in the given order. */
    static Row medianBy(List<Row> rows, Comparator<Row> order) {
        if (rows.size() % 2 == 0) {
            throw new IllegalArgumentException("median needs an odd number of seeds: " + rows.size());
        }
        List<Row> sorted = new ArrayList<>(rows);
        sorted.sort(order);
        return sorted.get(sorted.size() / 2);
    }

    static long medianSearches(List<Row> rows) {
        return medianBy(rows, Comparator.comparingLong(Row::listSearches)).listSearches();
    }

    private static String sources(List<Run> runs) {
        return Arrays.toString(runs.stream().map(Run::source).toArray());
    }

    static String report(Outcome o) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Go or no-go decision (simulated data, D9)\n\n");
        sb.append("Verdict: **").append(o.verdict()).append("**\n\n");
        sb.append("Version: ").append(o.commit()).append("\n\n");
        if (!o.problems().isEmpty()) {
            sb.append("No verdict because:\n");
            o.problems().forEach(p -> sb.append("- ").append(p).append('\n'));
            sb.append('\n');
        }
        if (!o.cells().isEmpty()) {
            sb.append("| Cell | Best qualifying TTL | Its median searches | Delete-affected | Repair | C1 | C2 | Wins |\n");
            sb.append("|---|---|---|---|---|---|---|---|\n");
            for (CellResult c : o.cells()) {
                sb.append(String.format(Locale.ROOT, "| %s | %s | %d | %d | %d | %s | %s | %s |%n", c.cell(), c.bestTtl(),
                        c.baselineSearches(), c.deleteAffectedSearches(), c.repairSearches(), c.c1() ? "yes" : "no",
                        c.c2() ? "yes" : "no", c.wins() ? "yes" : "no"));
            }
            sb.append('\n');
            Map<Integer, Integer> w = new HashMap<>(o.winsBySize());
            w.forEach((n, k) -> sb.append("Winning cells at ").append(n).append(" products: ").append(k).append(" of 8\n"));
        }
        return sb.toString();
    }
}
