package hybridcache.sim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The decision program of D14 on made-up results. */
class DecisionD14Test {
    static final long READS = 200_000;

    /** Median searches of one cell at the main budget. The best TTL needs 1,000, so 700 meets C1 exactly. */
    record Values(long deleteAffected, long shrink, long smallOnly) {
    }

    /** Shrink wins and needs 30% fewer searches than small entries only, which lose. */
    static final Values FULL_HELPS = new Values(1_000, 700, 1_000);
    /** Shrink and small entries only both win, and full entries do not help enough. */
    static final Values BOTH_WIN = new Values(1_000, 699, 700);
    /** Shrink wins, small entries only do not, but full entries still help less than 30%. */
    static final Values ONLY_SHRINK_WINS = new Values(1_000, 700, 999);
    /** Neither wins, because of one search too many. */
    static final Values NONE_WINS = new Values(1_000, 701, 701);
    /** Small entries only win and shrink does not. It cannot happen with 64 dimensions, but the rule must hold. */
    static final Values ONLY_SMALL_WINS = new Values(1_000, 701, 700);

    static DecisionD14.Row row(String strategy, long budget, int dims, int bytes, long stale, long searches) {
        boolean independent = strategy.startsWith("ttl") || strategy.equals("clear-all");
        return new DecisionD14.Row(new Decision.Row(strategy, budget, independent, READS, stale, searches), dims, bytes,
                searches, 0, 0, 0, 10, 4, 1_000, 2_000);
    }

    static DecisionD14.Run run(int n, double a, int rate, String mix, long seed, String commit, Values v) {
        List<DecisionD14.Row> rows = new ArrayList<>();
        rows.add(row("no-cache", 0, 0, 0, 0, 2 * READS));
        for (long t : Strategies.TTL_SWEEP) {
            // ttl-100 is fresh and cheap, shorter ones cost more, longer ones are too stale.
            rows.add(row("ttl-" + t, 150, 0, 0, t > 100 ? READS / 10 : 0, t == 100 ? 1_000 : t < 100 ? 3_000 - t : 100));
        }
        rows.add(row("clear-all", 150, 0, 0, 0, 50_000));
        for (DecisionD14.Setting s : DecisionD14.settings()) {
            long other = s.equals(DecisionD14.MAIN) ? 0 : 5_000; // the values of the extra checks must not be used
            rows.add(row("delete-affected", s.budgetEntries(), s.vectorDims(), s.listEntryBytes(), 0, v.deleteAffected() + other));
            rows.add(row("shrink", s.budgetEntries(), s.vectorDims(), s.listEntryBytes(), 0, v.shrink() + other));
            rows.add(row("full-only", s.budgetEntries(), s.vectorDims(), s.listEntryBytes(), 0, 2_000 + other));
            if (s.listEntryBytes() == 16) { // small entries hold no lists, so the 8-byte check has no such row
                rows.add(row("small-only", s.budgetEntries(), s.vectorDims(), s.listEntryBytes(), 0, v.smallOnly() + other));
            }
        }
        String source = Decision.Run.cellKey(n, a, rate, mix) + " seed " + seed;
        return new DecisionD14.Run(new Decision.Run(source, commit, n, 5_000, a, rate, mix, seed, 20_000, 200_000,
                rows.stream().map(DecisionD14.Row::base).toList()), rows);
    }

    /** All 80 runs; {@code values} gets the cell key and the seed. */
    static List<DecisionD14.Run> runs(BiFunction<String, Long, Values> values) {
        List<DecisionD14.Run> out = new ArrayList<>();
        for (WorkloadConfig c : Batch.d14Plan()) {
            String cell = Decision.Run.cellKey(c.products(), c.zipfAlpha(), c.changesPer1000(), c.mix().name());
            out.add(run(c.products(), c.zipfAlpha(), c.changesPer1000(), c.mix().name(), c.seed(), "abc1234",
                    values.apply(cell, c.seed())));
        }
        return out;
    }

    /** The first cells of each size get {@code first}, the others {@code rest}. */
    static List<DecisionD14.Run> cells(int at10k, int at100k, Values first, Values rest) {
        List<String> all = Decision.decisionCells();
        return runs((cell, seed) -> {
            int i = all.indexOf(cell);
            return (i < 8 ? i < at10k : i - 8 < at100k) ? first : rest;
        });
    }

    static DecisionD14.Result result(List<DecisionD14.Run> runs) {
        return DecisionD14.decide(runs).result();
    }

    // ---------------------------------------------------------------- verdict and simplicity rule

    @Test
    void theVerdictOrderIsThatOfD9() {
        assertEquals(DecisionD14.Result.GO_WITH_SHRINK, result(cells(8, 8, FULL_HELPS, NONE_WINS)));
        assertEquals(DecisionD14.Result.GO_WITH_SHRINK, result(cells(4, 4, FULL_HELPS, NONE_WINS)));
        assertEquals(DecisionD14.Result.DISCUSS, result(cells(8, 3, FULL_HELPS, NONE_WINS)));
        assertEquals(DecisionD14.Result.DISCUSS, result(cells(1, 8, FULL_HELPS, NONE_WINS)));
        assertEquals(DecisionD14.Result.NO_GO, result(cells(8, 0, FULL_HELPS, NONE_WINS)));
        assertEquals(DecisionD14.Result.NO_GO, result(cells(0, 2, FULL_HELPS, NONE_WINS))); // zero comes first
    }

    @Test
    void fullEntriesStayIfTheyHelpInFourCellsAtOneSize() {
        assertEquals(DecisionD14.Result.GO_WITH_SHRINK, result(cells(4, 0, FULL_HELPS, BOTH_WIN)));
        assertEquals(DecisionD14.Result.GO_WITH_SHRINK, result(cells(0, 4, FULL_HELPS, BOTH_WIN)));
        // Three cells at each size are six in total, but not four at one size. Small entries only win 5 of 8 each.
        assertEquals(DecisionD14.Result.GO_WITH_SMALL_ENTRIES_ONLY, result(cells(3, 3, FULL_HELPS, BOTH_WIN)));
    }

    @Test
    void smallEntriesOnlyNeedTheirOwnGo() {
        assertEquals(DecisionD14.Result.GO_WITH_SMALL_ENTRIES_ONLY, result(cells(8, 8, BOTH_WIN, BOTH_WIN)));
        assertEquals(DecisionD14.Result.GO_WITH_SMALL_ENTRIES_ONLY, result(cells(4, 4, BOTH_WIN, ONLY_SHRINK_WINS)));
        assertEquals(DecisionD14.Result.DISCUSS, result(cells(3, 8, BOTH_WIN, ONLY_SHRINK_WINS)));
        assertEquals(DecisionD14.Result.DISCUSS, result(cells(0, 0, BOTH_WIN, ONLY_SHRINK_WINS)));
    }

    /**
     * In the tests above, delete-affected needs as many searches as the best TTL, so C1 and C2 always agree. Here they
     * differ: 700 is 30% below the TTL (1,000), but not 30% below delete-affected (990). An outside reviewer removed C2
     * from the program, and no test failed.
     */
    @Test
    void smallEntriesOnlyMustAlsoPassC2() {
        DecisionD14.Outcome o = DecisionD14.decide(runs((c, s) -> new Values(990, 690, 700)));
        for (DecisionD14.CellResult cell : o.cells().get(DecisionD14.MAIN)) {
            assertTrue(cell.shrinkWins() && cell.smallOnlyC1() && !cell.smallOnlyC2() && !cell.fullEntriesHelp());
        }
        assertEquals(Decision.Verdict.GO, o.shrinkVerdict());
        assertEquals(Decision.Verdict.NO_GO, o.smallOnlyVerdict());
        assertEquals(DecisionD14.Result.DISCUSS, o.result());
    }

    /** The same for the other three conditions. */
    @Test
    void theOtherConditionsAreAlsoNeededAlone() {
        // Small entries only: 701 is 30% below delete-affected (2,000), but not 30% below the TTL (1,000).
        DecisionD14.Outcome small = DecisionD14.decide(runs((c, s) -> new Values(2_000, 700, 701)));
        assertEquals(Decision.Verdict.GO, small.shrinkVerdict());
        assertEquals(Decision.Verdict.NO_GO, small.smallOnlyVerdict());
        assertEquals(DecisionD14.Result.DISCUSS, small.result());
        // Shrink fails only C1, then only C2.
        assertEquals(DecisionD14.Result.NO_GO, result(runs((c, s) -> new Values(2_000, 701, 2_000))));
        assertEquals(DecisionD14.Result.NO_GO, result(runs((c, s) -> new Values(990, 700, 990))));
    }

    /** The simplicity rule is applied only after a "go" for shrink. */
    @Test
    void smallEntriesOnlyCannotRescueShrink() {
        DecisionD14.Outcome o = DecisionD14.decide(cells(8, 8, ONLY_SMALL_WINS, ONLY_SMALL_WINS));
        assertEquals(DecisionD14.Result.NO_GO, o.result());
        assertEquals(Decision.Verdict.GO, o.smallOnlyVerdict());
        assertEquals(DecisionD14.Result.DISCUSS, result(cells(3, 8, BOTH_WIN, ONLY_SMALL_WINS)));
    }

    @Test
    void thirtyPercentLimitsAreInclusiveAndExact() {
        DecisionD14.CellResult at = main(runs((c, s) -> new Values(1_000, 700, 1_000))).getFirst();
        assertTrue(at.shrinkC1() && at.shrinkC2() && at.fullEntriesHelp());
        DecisionD14.CellResult over = main(runs((c, s) -> new Values(1_001, 701, 1_001))).getFirst();
        assertTrue(!over.shrinkC1() && !over.shrinkC2() && !over.fullEntriesHelp());
        assertEquals("ttl-100", at.bestTtl());
        assertEquals(1_000, at.baselineSearches());
    }

    @Test
    void mediansOverTheFiveSeeds() {
        long[] shrink = {100, 9_000, 700, 5_000, 100}; // seeds 6 to 10: median 700
        DecisionD14.CellResult cell = main(runs((c, s) -> new Values(1_000, shrink[(int) (s - 6)], 1_000))).getFirst();
        assertEquals(700, cell.shrink());
    }

    private static List<DecisionD14.CellResult> main(List<DecisionD14.Run> runs) {
        return DecisionD14.decide(runs).cells().get(DecisionD14.MAIN);
    }

    /** The extra checks are counted, but they do not change the result. */
    @Test
    void sensitivityChecksDoNotDecide() {
        DecisionD14.Outcome o = DecisionD14.decide(cells(8, 8, FULL_HELPS, FULL_HELPS));
        assertEquals(DecisionD14.Result.GO_WITH_SHRINK, o.result());
        assertEquals(5, o.cells().size());
        for (DecisionD14.Setting check : DecisionD14.settings()) {
            long wins = o.cells().get(check).stream().filter(DecisionD14.CellResult::shrinkWins).count();
            assertEquals(check.equals(DecisionD14.MAIN) ? 16 : 0, wins, check.label());
        }
    }

    // ---------------------------------------------------------------- no verdict

    private static void assertNoVerdict(List<DecisionD14.Run> runs, String problem) {
        DecisionD14.Outcome o = DecisionD14.decide(runs);
        assertEquals(DecisionD14.Result.NO_VERDICT, o.result());
        assertTrue(o.problems().stream().anyMatch(p -> p.contains(problem)), problem + " not in " + o.problems());
    }

    private static List<DecisionD14.Run> changeFirst(UnaryOperator<DecisionD14.Run> change) {
        List<DecisionD14.Run> runs = cells(8, 8, FULL_HELPS, FULL_HELPS);
        runs.set(0, change.apply(runs.getFirst()));
        return runs;
    }

    private static DecisionD14.Run with(DecisionD14.Run r, String commit, long seed, long measured) {
        Decision.Run b = r.base();
        return new DecisionD14.Run(new Decision.Run(b.source(), commit, b.products(), b.queries(), b.alpha(), b.rate(),
                b.mix(), seed, b.warmup(), measured, b.rows()), r.rows());
    }

    @Test
    void noVerdictForMissingDuplicatedOrOtherRuns() {
        List<DecisionD14.Run> missing = cells(8, 8, FULL_HELPS, FULL_HELPS);
        missing.remove(17);
        assertNoVerdict(missing, "missing run");
        List<DecisionD14.Run> duplicated = cells(8, 8, FULL_HELPS, FULL_HELPS);
        duplicated.add(duplicated.get(3));
        assertNoVerdict(duplicated, "duplicated run");
        assertNoVerdict(changeFirst(r -> with(r, "def5678", 6, 200_000)), "different versions");
        assertNoVerdict(changeFirst(r -> with(r, "abc1234-dirty", 6, 200_000)), "uncommitted");
        assertNoVerdict(changeFirst(r -> with(r, "abc1234", 6, 20_000)), "other settings");
    }

    /** Seeds 1 to 5 were seen before the design was chosen, so a run with one of them blocks the verdict. */
    @Test
    void onlySeeds6To10Count() {
        List<DecisionD14.Run> extra = cells(8, 8, FULL_HELPS, FULL_HELPS);
        extra.add(with(extra.getFirst(), "abc1234", 1, 200_000));
        assertNoVerdict(extra, "unexpected seed 1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-cache", "clear-all", "delete-affected", "shrink", "full-only", "small-only"})
    void aStaleExactStrategyBlocksTheVerdict(String strategy) {
        // Only its last row is stale. For the strategies with a budget, that is a row of an extra check.
        assertNoVerdict(changeFirst(r -> {
            List<DecisionD14.Row> rows = new ArrayList<>(r.rows());
            for (int i = rows.size() - 1; i >= 0; i--) {
                DecisionD14.Row old = rows.get(i);
                if (old.base().strategy().equals(strategy)) {
                    rows.set(i, row(strategy, old.base().budgetEntries(), old.vectorDims(), old.listEntryBytes(), 1,
                            old.base().listSearches()));
                    break;
                }
            }
            return new DecisionD14.Run(r.base(), rows);
        }), strategy + " returned stale results");
    }

    @Test
    void aMissingRowBlocksTheVerdict() {
        for (int i = 18; i < 37; i++) {
            int index = i;
            assertNoVerdict(changeFirst(r -> {
                List<DecisionD14.Row> rows = new ArrayList<>(r.rows());
                rows.remove(index);
                return new DecisionD14.Run(r.base(), rows);
            }), "0 rows for");
        }
    }

    // ---------------------------------------------------------------- the same TTL rule as D9, and the report

    /** On the 80 saved D9 runs, the best TTL and its searches must be those that the D9 program found. */
    @Test
    void theBestTtlIsChosenAsInD9() throws IOException {
        List<Decision.Run> saved = RunStore.load(Path.of("..", "runs", "m2", "decision"));
        Map<String, List<Decision.Run>> byCell = new HashMap<>();
        saved.forEach(r -> byCell.computeIfAbsent(r.cellKey(), c -> new ArrayList<>()).add(r));
        List<Decision.CellResult> d9 = Decision.decide(saved).cells();
        assertEquals(16, d9.size());
        for (Decision.CellResult cell : d9) {
            DecisionD14.Baseline b = DecisionD14.baseline(byCell.get(cell.cell()), new ArrayList<>());
            assertEquals(cell.bestTtl(), b.ttl(), cell.cell());
            assertEquals(cell.baselineSearches(), b.searches(), cell.cell());
        }
    }

    @Test
    void theReportNamesTheResultAndEveryCheck() {
        String report = DecisionD14.report(DecisionD14.decide(cells(3, 3, FULL_HELPS, BOTH_WIN)));
        assertTrue(report.contains("Result: **GO_WITH_SMALL_ENTRIES_ONLY**"), report);
        assertTrue(report.contains("Verdict for shrink: GO"), report);
        for (DecisionD14.Setting s : DecisionD14.settings()) {
            assertTrue(report.contains(s.label()), s.label());
        }
        for (String cell : Decision.decisionCells()) {
            assertTrue(report.contains(cell), cell);
        }
    }

    // ---------------------------------------------------------------- the plans

    @Test
    void thePlansHave80RunsEach() {
        List<WorkloadConfig> d14 = Batch.d14Plan();
        assertEquals(80, d14.stream().distinct().count());
        assertEquals(List.of(6L, 7L, 8L, 9L, 10L), d14.stream().map(WorkloadConfig::seed).distinct().sorted().toList());
        List<WorkloadConfig> d9 = Batch.decisionPlan();
        assertEquals(80, d9.stream().distinct().count());
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L), d9.stream().map(WorkloadConfig::seed).distinct().sorted().toList());
        // Apart from the seeds, both plans are the same 16 cells in the same order.
        for (int i = 0; i < 80; i++) {
            WorkloadConfig a = d9.get(i);
            WorkloadConfig b = d14.get(i);
            assertEquals(new WorkloadConfig(a.products(), a.queries(), a.zipfAlpha(), a.changesPer1000(), a.mix(), a.seed() + 5), b);
        }
    }

    /** The numbers of D14 written out, so that a changed constant cannot go unnoticed. */
    @Test
    void theSettingsAreThoseOfTheText() {
        assertEquals(new SimParams(10, 100, 10, 60), D14.PARAMS);
        Workload workload = new Workload(new WorkloadConfig(100, 10, 0.9, 10, ChangeMix.BALANCED, 15));
        Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
        SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), 111);
        List<String> rows = D14.lineUp(scoring, backend).stream().map(r -> r.entrant().strategy().name() + " "
                + r.entrant().budgetBytes() + " " + r.vectorDims() + " " + r.listEntryBytes()).toList();
        assertEquals(37, rows.size());
        assertEquals("no-cache 0 0 0", rows.getFirst());
        assertEquals("ttl-1 792000 0 0", rows.get(1));
        assertEquals("ttl-100000 792000 0 0", rows.get(16));
        assertEquals("clear-all 792000 0 0", rows.get(17));
        assertEquals(List.of(
                "delete-affected 7920000 384 16", "shrink 7920000 384 16", "full-only 7920000 384 16", "small-only 7920000 384 16",
                "delete-affected 2640000 384 16", "shrink 2640000 384 16", "full-only 2640000 384 16", "small-only 2640000 384 16",
                "delete-affected 792000 384 16", "shrink 792000 384 16", "full-only 792000 384 16", "small-only 792000 384 16",
                "delete-affected 7920000 384 8", "shrink 7920000 384 8", "full-only 7920000 384 8",
                "delete-affected 7920000 64 16", "shrink 7920000 64 16", "full-only 7920000 64 16", "small-only 7920000 64 16"),
                rows.subList(18, 37));
    }

    /** The 37 rows of D15, and that a real (short) run writes them in the form that the decision reads. */
    @Test
    void aRunHasThe37RowsThatTheDecisionNeeds() {
        WorkloadConfig config = new WorkloadConfig(1_000, 200, 0.9, 10, ChangeMix.BALANCED, 15);
        CellRunner.Output o = CellRunner.runD14(config, 200, 1_000, new String[]{"test"});
        assertEquals(37, o.results().size());
        DecisionD14.Run run = RunStore.d14Run("test", o.runJson(), o.results());
        for (DecisionD14.Setting s : DecisionD14.settings()) {
            for (String strategy : List.of("delete-affected", "shrink", "full-only", "small-only")) {
                long found = run.rows().stream().filter(r -> s.matches(r) && r.base().strategy().equals(strategy)).count();
                assertEquals(strategy.equals("small-only") && s.listEntryBytes() == 8 ? 0 : 1, found, s + " " + strategy);
            }
        }
        for (DecisionD14.Row r : run.rows()) {
            assertEquals(1_000, r.base().reads());
            assertEquals(r.base().strategy().startsWith("ttl") || r.base().strategy().equals("clear-all"),
                    r.base().budgetIndependent());
        }
    }
}
