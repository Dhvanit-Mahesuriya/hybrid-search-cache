package hybridcache.sim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * The decision of D14 on its 80 saved runs with seeds 6 to 10. The rules are those of D9 (see Decision, which stays
 * as it is), with shrink in the place of repair, followed by the simplicity rule:
 *
 * <ul>
 *   <li>C1: median searches of shrink &lt;= 0.70 x those of the best qualifying TTL. C2: &lt;= 0.70 x
 *       delete-affected's. A cell wins if both hold. 0 winning cells at either size: no-go. Otherwise 1 to 3 at
 *       either size: stop and discuss. Otherwise go.</li>
 *   <li>Only after a "go": keep full entries if shrink needs &lt;= 0.70 x the searches of small entries only in at
 *       least 4 of 8 cells at one of the sizes. Otherwise small entries only replace shrink, if they get a "go" by
 *       the same rules. If they do not: stop and discuss.</li>
 *   <li>The other budgets, the 8-byte check and the 64-dimension check are reported, but decide nothing.</li>
 * </ul>
 * All comparisons are exact integer arithmetic.
 */
final class DecisionD14 {
    enum Result { GO_WITH_SHRINK, GO_WITH_SMALL_ENTRIES_ONLY, DISCUSS, NO_GO, NO_VERDICT }

    /** One saved row. The counted sizes are 0 for strategies that store no query vector. */
    record Row(Decision.Row base, int vectorDims, int listEntryBytes, long first, long evicted, long invalidated,
               long refill, long endEntries, long endSmall, double readNanos, double changeNanos) {
    }

    record Run(Decision.Run base, List<Row> rows) {
    }

    /** One budget with one way to count memory. */
    record Setting(String label, int budgetEntries, int vectorDims, int listEntryBytes) {
        boolean matches(Row r) {
            return r.base().budgetEntries() == budgetEntries && r.vectorDims() == vectorDims
                    && r.listEntryBytes() == listEntryBytes;
        }
    }

    static final Setting MAIN = new Setting("Main budget, 384 dimensions (decides)", D14.BUDGET_ENTRIES[0],
            D14.VECTOR_DIMS, D14.LIST_ENTRY_BYTES);

    private static final List<Setting> CHECKS = List.of(
            new Setting("2,640,000 bytes (500 entries)", D14.BUDGET_ENTRIES[1], D14.VECTOR_DIMS, D14.LIST_ENTRY_BYTES),
            new Setting("792,000 bytes (150 entries)", D14.BUDGET_ENTRIES[2], D14.VECTOR_DIMS, D14.LIST_ENTRY_BYTES),
            new Setting("8 bytes per list entry", D14.BUDGET_ENTRIES[0], D14.VECTOR_DIMS, D14.CHECK_LIST_ENTRY_BYTES),
            new Setting("64 dimensions", D14.BUDGET_ENTRIES[0], D14.CHECK_VECTOR_DIMS, D14.LIST_ENTRY_BYTES));

    /** The best qualifying TTL and its median searches, or no cache if none qualifies. */
    record Baseline(String ttl, long searches) {
    }

    /** Median searches of one cell under one setting. */
    record CellResult(String cell, int products, String bestTtl, long baselineSearches, long deleteAffected,
                      long shrink, long fullOnly, long smallOnly) {
        boolean shrinkC1() {
            return thirtyPercentFewer(shrink, baselineSearches);
        }

        boolean shrinkC2() {
            return thirtyPercentFewer(shrink, deleteAffected);
        }

        boolean shrinkWins() {
            return shrinkC1() && shrinkC2();
        }

        boolean smallOnlyC1() {
            return thirtyPercentFewer(smallOnly, baselineSearches);
        }

        boolean smallOnlyC2() {
            return thirtyPercentFewer(smallOnly, deleteAffected);
        }

        boolean smallOnlyWins() {
            return smallOnlyC1() && smallOnlyC2();
        }

        /** The simplicity rule for one cell: shrink needs at least 30% fewer searches than small entries only. */
        boolean fullEntriesHelp() {
            return thirtyPercentFewer(shrink, smallOnly);
        }

        private static boolean thirtyPercentFewer(long searches, long comparedWith) {
            return 10 * searches <= 7 * comparedWith;
        }
    }

    /** {@code details}: per cell and strategy at the main setting, the row of the run with the median searches. */
    record Outcome(Result result, Decision.Verdict shrinkVerdict, Decision.Verdict smallOnlyVerdict,
                   List<String> problems, Map<Setting, List<CellResult>> cells, List<Detail> details, String commit) {
    }

    /** What D14 asks to report beside the verdict. The CPU times are medians over the seeds of the mean times. */
    record Detail(String cell, String strategy, Row medianRun, double readNanos, double changeNanos) {
    }

    private DecisionD14() {
    }

    static List<Setting> settings() {
        List<Setting> all = new ArrayList<>();
        all.add(MAIN);
        all.addAll(CHECKS);
        return all;
    }

    static Outcome decide(List<Run> runs) {
        List<String> problems = new ArrayList<>();
        Map<String, List<Run>> byCell = usableRuns(runs, problems);
        String commit = checkVersions(byCell, problems);
        byCell.values().forEach(seeds -> seeds.forEach(r -> checkRun(r, problems)));
        if (!problems.isEmpty()) {
            return noVerdict(problems, Map.of(), commit);
        }
        Map<Setting, List<CellResult>> cells = new LinkedHashMap<>();
        for (Setting setting : settings()) {
            List<CellResult> results = new ArrayList<>();
            for (Map.Entry<String, List<Run>> cell : byCell.entrySet()) {
                CellResult r = evaluate(cell.getKey(), cell.getValue(), setting, problems);
                if (r != null) {
                    results.add(r);
                }
            }
            cells.put(setting, results);
        }
        if (!problems.isEmpty()) {
            return noVerdict(problems, cells, commit);
        }
        List<CellResult> main = cells.get(MAIN);
        Decision.Verdict shrink = verdict(main, CellResult::shrinkWins);
        Decision.Verdict smallOnly = verdict(main, CellResult::smallOnlyWins);
        Result result = switch (shrink) {
            case GO -> simplicityRule(main, smallOnly);
            case DISCUSS -> Result.DISCUSS;
            case NO_GO -> Result.NO_GO;
            case NO_VERDICT -> Result.NO_VERDICT;
        };
        return new Outcome(result, shrink, smallOnly, List.of(), cells, details(byCell), commit);
    }

    private static Outcome noVerdict(List<String> problems, Map<Setting, List<CellResult>> cells, String commit) {
        return new Outcome(Result.NO_VERDICT, Decision.Verdict.NO_VERDICT, Decision.Verdict.NO_VERDICT, problems, cells,
                List.of(), commit);
    }

    /** The verdict order of D9. */
    private static Decision.Verdict verdict(List<CellResult> cells, Predicate<CellResult> wins) {
        long fewest = Long.MAX_VALUE;
        for (int n : Decision.SIZES) {
            fewest = Math.min(fewest, count(cells, n, wins));
        }
        return fewest == 0 ? Decision.Verdict.NO_GO : fewest <= 3 ? Decision.Verdict.DISCUSS : Decision.Verdict.GO;
    }

    /** Only after a "go" for shrink. */
    private static Result simplicityRule(List<CellResult> cells, Decision.Verdict smallOnly) {
        for (int n : Decision.SIZES) {
            if (count(cells, n, CellResult::fullEntriesHelp) >= 4) {
                return Result.GO_WITH_SHRINK;
            }
        }
        return smallOnly == Decision.Verdict.GO ? Result.GO_WITH_SMALL_ENTRIES_ONLY : Result.DISCUSS;
    }

    static long count(List<CellResult> cells, int products, Predicate<CellResult> test) {
        return cells.stream().filter(c -> c.products() == products).filter(test).count();
    }

    // ---------------------------------------------------------------- which runs count (conditions of D9)

    /** Exactly one run per cell and seed 6 to 10. Runs of other cells are ignored; other seeds are a problem. */
    private static Map<String, List<Run>> usableRuns(List<Run> runs, List<String> problems) {
        Map<String, List<Run>> out = new LinkedHashMap<>();
        for (String cell : Decision.decisionCells()) {
            Map<Long, List<Run>> bySeed = new TreeMap<>();
            for (Run r : runs) {
                if (r.base().cellKey().equals(cell)) {
                    bySeed.computeIfAbsent(r.base().seed(), s -> new ArrayList<>()).add(r);
                }
            }
            List<Run> used = new ArrayList<>();
            for (long seed = D14.FIRST_SEED; seed <= D14.LAST_SEED; seed++) {
                List<Run> found = bySeed.getOrDefault(seed, List.of());
                if (found.isEmpty()) {
                    problems.add("missing run: " + cell + " seed " + seed);
                } else if (found.size() > 1) {
                    problems.add("duplicated run: " + cell + " seed " + seed + " "
                            + found.stream().map(r -> r.base().source()).toList());
                } else {
                    used.add(found.getFirst());
                }
            }
            for (long seed : bySeed.keySet()) {
                if (seed < D14.FIRST_SEED || seed > D14.LAST_SEED) {
                    problems.add("unexpected seed " + seed + " in " + cell);
                }
            }
            out.put(cell, used);
        }
        return out;
    }

    private static String checkVersions(Map<String, List<Run>> byCell, List<String> problems) {
        TreeMap<String, String> sourceByCommit = new TreeMap<>();
        for (List<Run> seeds : byCell.values()) {
            for (Run r : seeds) {
                String commit = String.valueOf(r.base().commit());
                sourceByCommit.putIfAbsent(commit, r.base().source());
                if (commit.equals("null") || commit.endsWith("-dirty") || commit.startsWith("unknown")) {
                    problems.add("run from an uncommitted or unknown version (" + commit + "): " + r.base().source());
                }
            }
        }
        if (sourceByCommit.size() > 1) {
            problems.add("runs from different versions: " + sourceByCommit.keySet());
        }
        return sourceByCommit.size() == 1 ? sourceByCommit.firstKey() : null;
    }

    private static void checkRun(Run run, List<String> problems) {
        Decision.Run b = run.base();
        if (b.warmup() != Decision.WARMUP || b.measured() != Decision.MEASURED || b.queries() != Decision.QUERIES) {
            problems.add(String.format(Locale.ROOT, "run with other settings than D14 (warmup %d, measured %d, queries %d): %s",
                    b.warmup(), b.measured(), b.queries(), b.source()));
        }
        for (Row r : run.rows()) {
            if (!r.base().strategy().startsWith("ttl") && r.base().staleReads() != 0) {
                problems.add(r.base().strategy() + " returned stale results (a simulator bug): " + b.source());
            }
        }
    }

    // ---------------------------------------------------------------- one cell

    private static CellResult evaluate(String cell, List<Run> seeds, Setting setting, List<String> problems) {
        Baseline baseline = baseline(seeds.stream().map(Run::base).toList(), problems);
        // Small entries hold no lists, so the 8-byte check has no row of its own: the 16-byte row is the same.
        Setting smallSetting = setting.listEntryBytes() == D14.LIST_ENTRY_BYTES ? setting : MAIN;
        List<Row> deleteAffected = rowsFor(seeds, "delete-affected", setting, problems);
        List<Row> shrink = rowsFor(seeds, "shrink", setting, problems);
        List<Row> fullOnly = rowsFor(seeds, "full-only", setting, problems);
        List<Row> smallOnly = rowsFor(seeds, "small-only", smallSetting, problems);
        if (baseline == null || deleteAffected == null || shrink == null || fullOnly == null || smallOnly == null) {
            return null;
        }
        return new CellResult(cell, seeds.getFirst().base().products(), baseline.ttl(), baseline.searches(),
                medianSearches(deleteAffected), medianSearches(shrink), medianSearches(fullOnly), medianSearches(smallOnly));
    }

    /** The baseline of C1, as in D9: median stale rate at most 1%, then the fewest median searches (ties: smaller TTL). */
    static Baseline baseline(List<Decision.Run> seeds, List<String> problems) {
        Baseline best = null;
        for (long t : Strategies.TTL_SWEEP) { // in ascending order, so a tie keeps the smaller TTL
            List<Decision.Row> rows = budgetFreeRows(seeds, "ttl-" + t, problems);
            if (rows == null) {
                return null;
            }
            Decision.Row medianStale = Decision.medianBy(rows, Decision::compareStaleRate);
            long searches = Decision.medianSearches(rows);
            if (medianStale.staleReads() * 100 <= medianStale.reads() && (best == null || searches < best.searches())) {
                best = new Baseline("ttl-" + t, searches);
            }
        }
        if (best != null) {
            return best;
        }
        List<Decision.Row> noCache = budgetFreeRows(seeds, "no-cache", problems);
        return noCache == null ? null : new Baseline("none qualifies: no-cache", Decision.medianSearches(noCache));
    }

    private static List<Decision.Row> budgetFreeRows(List<Decision.Run> seeds, String strategy, List<String> problems) {
        List<Decision.Row> out = new ArrayList<>();
        for (Decision.Run run : seeds) {
            List<Decision.Row> match = run.rows().stream().filter(r -> r.strategy().equals(strategy)).toList();
            if (match.size() != 1) {
                problems.add(match.size() + " rows for " + strategy + " in " + run.source());
                return null;
            }
            out.add(match.getFirst());
        }
        return out;
    }

    private static List<Row> rowsFor(List<Run> seeds, String strategy, Setting setting, List<String> problems) {
        List<Row> out = new ArrayList<>();
        for (Run run : seeds) {
            List<Row> match = run.rows().stream()
                    .filter(r -> r.base().strategy().equals(strategy) && setting.matches(r)).toList();
            if (match.size() != 1) {
                problems.add(match.size() + " rows for " + strategy + " (" + setting.label() + ") in " + run.base().source());
                return null;
            }
            out.add(match.getFirst());
        }
        return out;
    }

    private static long medianSearches(List<Row> rows) {
        return Decision.medianSearches(rows.stream().map(Row::base).toList());
    }

    private static List<Detail> details(Map<String, List<Run>> byCell) {
        List<Detail> out = new ArrayList<>();
        for (Map.Entry<String, List<Run>> cell : byCell.entrySet()) {
            for (String strategy : List.of("delete-affected", "shrink", "full-only", "small-only")) {
                List<Row> rows = rowsFor(cell.getValue(), strategy, MAIN, new ArrayList<>());
                Decision.Row middle = Decision.medianBy(rows.stream().map(Row::base).toList(),
                        (a, b) -> Long.compare(a.listSearches(), b.listSearches()));
                Row medianRun = rows.stream().filter(r -> r.base() == middle).findFirst().orElseThrow();
                out.add(new Detail(cell.getKey(), strategy, medianRun, median(rows, Row::readNanos),
                        median(rows, Row::changeNanos)));
            }
        }
        return out;
    }

    private static double median(List<Row> rows, ToDoubleFunction<Row> value) {
        List<Double> sorted = new ArrayList<>(rows.stream().mapToDouble(value).boxed().toList());
        Collections.sort(sorted);
        return sorted.get(sorted.size() / 2);
    }

    // ---------------------------------------------------------------- report

    static String report(Outcome o) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Go or no-go decision (simulated data, D14)\n\n");
        sb.append("Result: **").append(o.result()).append("**\n\n");
        sb.append("- Verdict for shrink: ").append(o.shrinkVerdict()).append('\n');
        sb.append("- Verdict for small entries only, by the same rules: ").append(o.smallOnlyVerdict()).append('\n');
        sb.append("- Version: ").append(o.commit()).append("\n\n");
        if (!o.problems().isEmpty()) {
            sb.append("No verdict because:\n");
            o.problems().forEach(p -> sb.append("- ").append(p).append('\n'));
            return sb.toString();
        }
        List<CellResult> main = o.cells().get(MAIN);
        sb.append("## Main budget, 384 dimensions\n\nMedian list-searches over seeds 6 to 10. ");
        sb.append("C1: at least 30% fewer than the best TTL. C2: at least 30% fewer than delete-affected.\n\n");
        sb.append("| Cell | Best qualifying TTL | Its searches | Delete-affected | Full only | Shrink | C1 | C2 | Wins "
                + "| Small only | C1 | C2 | Wins | Shrink 30% below small only |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (CellResult c : main) {
            sb.append(String.format(Locale.ROOT, "| %s | %s | %d | %d | %d | %d | %s | %s | %s | %d | %s | %s | %s | %s |\n",
                    c.cell(), c.bestTtl(), c.baselineSearches(), c.deleteAffected(), c.fullOnly(), c.shrink(),
                    yes(c.shrinkC1()), yes(c.shrinkC2()), yes(c.shrinkWins()), c.smallOnly(), yes(c.smallOnlyC1()),
                    yes(c.smallOnlyC2()), yes(c.smallOnlyWins()), yes(c.fullEntriesHelp())));
        }
        sb.append("\n## Winning cells of 8, and the checks that decide nothing\n\n");
        sb.append("| Setting | Products | Shrink wins | Small only wins | Shrink 30% below small only |\n|---|---|---|---|---|\n");
        for (Map.Entry<Setting, List<CellResult>> e : o.cells().entrySet()) {
            for (int n : Decision.SIZES) {
                sb.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d |\n", e.getKey().label(), n,
                        count(e.getValue(), n, CellResult::shrinkWins), count(e.getValue(), n, CellResult::smallOnlyWins),
                        count(e.getValue(), n, CellResult::fullEntriesHelp)));
            }
        }
        sb.append("\n## Beside the verdict (main budget, 384 dimensions)\n\n");
        sb.append("Searches by cause and entries at the end come from the run with the median number of searches. "
                + "CPU times are medians of the mean times, without the searches themselves.\n\n");
        sb.append("| Cell | Strategy | Searches | First | Evicted | Invalidated | Refill | Full at the end | Small at the end "
                + "| us per change | us per read |\n|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Detail d : o.details()) {
            Row r = d.medianRun();
            sb.append(String.format(Locale.ROOT, "| %s | %s | %d | %d | %d | %d | %d | %d | %d | %.1f | %.2f |\n", d.cell(),
                    d.strategy(), r.base().listSearches(), r.first(), r.evicted(), r.invalidated(), r.refill(),
                    r.endEntries() - r.endSmall(), r.endSmall(), d.changeNanos() / 1_000, d.readNanos() / 1_000));
        }
        return sb.toString();
    }

    private static String yes(boolean b) {
        return b ? "yes" : "no";
    }
}
