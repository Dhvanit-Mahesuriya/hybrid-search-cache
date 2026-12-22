package hybridcache.sim;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The decision program on made-up results (review item 3). */
class DecisionTest {
    static final long READS = 200_000;

    /** Made-up values of one run: a cheap TTL (ttl-100), delete-affected, repair, no cache. */
    record Values(long cheapTtlStale, long cheapTtlSearches, long daSearches, long repairSearches) {
    }

    static final Values WIN = new Values(0, 1_000, 1_000, 700); // both limits exactly met
    static final Values LOSE = new Values(0, 1_000, 1_000, 701);

    static Decision.Run run(String cell, int n, double a, int rate, String mix, long seed, String commit, Values v) {
        List<Decision.Row> rows = new ArrayList<>();
        rows.add(new Decision.Row("no-cache", 0, false, READS, 0, 2 * READS));
        for (long t : Strategies.TTL_SWEEP) {
            if (t == 100) {
                rows.add(new Decision.Row("ttl-100", 500, true, READS, v.cheapTtlStale(), v.cheapTtlSearches()));
            } else if (t < 100) { // fresh but expensive
                rows.add(new Decision.Row("ttl-" + t, 500, true, READS, 0, 3_000 - t));
            } else { // cheap but too stale
                rows.add(new Decision.Row("ttl-" + t, 500, true, READS, READS / 10, 100));
            }
        }
        rows.add(new Decision.Row("clear-all", 500, true, READS, 0, 50_000));
        for (long budget : new long[]{1_500, 500, 5_000}) {
            long extra = budget == 1_500 ? 0 : 1; // other budgets must not be used
            rows.add(new Decision.Row("delete-affected", budget, false, READS, 0, v.daSearches() + extra));
            rows.add(new Decision.Row("repair", budget, false, READS, 0, v.repairSearches() + extra));
        }
        return new Decision.Run(cell + " seed " + seed, commit, n, 5_000, a, rate, mix, seed, 20_000, 200_000, rows);
    }

    /** All 80 runs; {@code values} gets the cell key and the seed. */
    static List<Decision.Run> runs(String commit, BiFunction<String, Long, Values> values) {
        List<Decision.Run> out = new ArrayList<>();
        for (int n : Decision.SIZES) {
            for (double a : Decision.ALPHAS) {
                for (int r : Decision.RATES) {
                    for (String m : Decision.MIXES) {
                        String cell = Decision.Run.cellKey(n, a, r, m);
                        for (long seed = 1; seed <= Decision.SEEDS; seed++) {
                            out.add(run(cell, n, a, r, m, seed, commit, values.apply(cell, seed)));
                        }
                    }
                }
            }
        }
        return out;
    }

    /** Values per cell from the number of winning cells wanted at each size (the first ones win). */
    static BiFunction<String, Long, Values> winning(int at10k, int at100k) {
        List<String> cells = Decision.decisionCells();
        return (cell, seed) -> {
            int index = cells.indexOf(cell);
            boolean small = index < 8;
            int position = small ? index : index - 8;
            return position < (small ? at10k : at100k) ? WIN : LOSE;
        };
    }

    @Test
    void goWhenFourOrMoreCellsWinAtBothSizes() {
        assertEquals(Decision.Verdict.GO, Decision.decide(runs("abc1234", winning(8, 8))).verdict());
        assertEquals(Decision.Verdict.GO, Decision.decide(runs("abc1234", winning(4, 4))).verdict());
    }

    @Test
    void discussWhenOneToThreeWinAtEitherSize() {
        assertEquals(Decision.Verdict.DISCUSS, Decision.decide(runs("abc1234", winning(8, 3))).verdict());
        assertEquals(Decision.Verdict.DISCUSS, Decision.decide(runs("abc1234", winning(1, 8))).verdict());
    }

    @Test
    void noGoWhenZeroWinAtEitherSize() {
        assertEquals(Decision.Verdict.NO_GO, Decision.decide(runs("abc1234", winning(0, 0))).verdict());
        assertEquals(Decision.Verdict.NO_GO, Decision.decide(runs("abc1234", winning(8, 0))).verdict());
        // The case D9 left with two answers: 0 at one size, 2 at the other. Zero comes first: no-go.
        assertEquals(Decision.Verdict.NO_GO, Decision.decide(runs("abc1234", winning(0, 2))).verdict());
    }

    @Test
    void thirtyPercentLimitIsInclusiveAndExact() {
        Decision.Outcome atLimit = Decision.decide(runs("abc1234", (c, s) -> WIN));
        assertTrue(atLimit.cells().stream().allMatch(Decision.CellResult::wins), "700 <= 0.70 x 1,000 meets the limit");
        Decision.Outcome over = Decision.decide(runs("abc1234", (c, s) -> LOSE));
        assertTrue(over.cells().stream().noneMatch(Decision.CellResult::c1), "701 > 0.70 x 1,000 misses it");
        assertEquals(Decision.Verdict.NO_GO, over.verdict());
    }

    @Test
    void onePercentLimitIsInclusiveAndExact() {
        // ttl-100 at exactly 1% stale (2,000 of 200,000) qualifies and is the best TTL.
        Decision.Outcome exact = Decision.decide(runs("abc1234", (c, s) -> new Values(2_000, 1_000, 1_000, 700)));
        assertEquals("ttl-100", exact.cells().getFirst().bestTtl());
        // One stale read more and it does not: the best is then the cheapest fresh TTL, ttl-50 (2,950 searches).
        Decision.Outcome over = Decision.decide(runs("abc1234", (c, s) -> new Values(2_001, 1_000, 1_000, 700)));
        assertEquals("ttl-50", over.cells().getFirst().bestTtl());
        assertEquals(2_950, over.cells().getFirst().baselineSearches());
    }

    @Test
    void mediansNotMeans() {
        long[] repair = {100, 100, 700, 5_000, 9_000}; // median 700, mean 2,980
        long[] stale = {0, 0, 2_000, 50_000, 90_000}; // median exactly 1%
        Decision.Outcome o = Decision.decide(runs("abc1234",
                (c, s) -> new Values(stale[(int) (s - 1)], 1_000, 1_000, repair[(int) (s - 1)])));
        Decision.CellResult cell = o.cells().getFirst();
        assertEquals(700, cell.repairSearches());
        assertEquals("ttl-100", cell.bestTtl());
        assertEquals(Decision.Verdict.GO, o.verdict());
    }

    @Test
    void noCacheIsTheBaselineWhenNoTtlQualifies() {
        List<Decision.Run> runs = new ArrayList<>();
        for (Decision.Run r : runs("abc1234", (c, s) -> WIN)) {
            List<Decision.Row> rows = r.rows().stream().map(row -> row.strategy().startsWith("ttl")
                    ? new Decision.Row(row.strategy(), row.budgetEntries(), true, READS, READS / 2, 10) : row).toList();
            runs.add(new Decision.Run(r.source(), r.commit(), r.products(), r.queries(), r.alpha(), r.rate(), r.mix(),
                    r.seed(), r.warmup(), r.measured(), rows));
        }
        Decision.CellResult cell = Decision.decide(runs).cells().getFirst();
        assertEquals("none qualifies: no-cache", cell.bestTtl());
        assertEquals(2 * READS, cell.baselineSearches());
    }

    @Test
    void noVerdictForMissingDuplicatedOrMixedRuns() {
        List<Decision.Run> missing = new ArrayList<>(runs("abc1234", winning(8, 8)));
        missing.remove(17);
        Decision.Outcome m = Decision.decide(missing);
        assertEquals(Decision.Verdict.NO_VERDICT, m.verdict());
        assertTrue(m.problems().getFirst().startsWith("missing run"), m.problems().toString());

        List<Decision.Run> duplicated = new ArrayList<>(runs("abc1234", winning(8, 8)));
        duplicated.add(duplicated.get(3));
        assertEquals(Decision.Verdict.NO_VERDICT, Decision.decide(duplicated).verdict());

        List<Decision.Run> mixed = new ArrayList<>(runs("abc1234", winning(8, 8)));
        Decision.Run first = mixed.getFirst();
        mixed.set(0, new Decision.Run(first.source(), "def5678", first.products(), first.queries(), first.alpha(),
                first.rate(), first.mix(), first.seed(), first.warmup(), first.measured(), first.rows()));
        assertEquals(Decision.Verdict.NO_VERDICT, Decision.decide(mixed).verdict());

        assertEquals(Decision.Verdict.NO_VERDICT, Decision.decide(runs("abc1234-dirty", winning(8, 8))).verdict());

        List<Decision.Run> shortRun = new ArrayList<>(runs("abc1234", winning(8, 8)));
        Decision.Run r = shortRun.getFirst();
        shortRun.set(0, new Decision.Run(r.source(), r.commit(), r.products(), r.queries(), r.alpha(), r.rate(), r.mix(),
                r.seed(), 2_000, 20_000, r.rows()));
        assertEquals(Decision.Verdict.NO_VERDICT, Decision.decide(shortRun).verdict());
    }

    @Test
    void staleExactStrategyBlocksTheVerdict() {
        List<Decision.Run> runs = new ArrayList<>(runs("abc1234", winning(8, 8)));
        Decision.Run r = runs.getFirst();
        List<Decision.Row> rows = r.rows().stream().map(row -> row.strategy().equals("repair")
                ? new Decision.Row("repair", row.budgetEntries(), false, READS, 1, row.listSearches()) : row).toList();
        runs.set(0, new Decision.Run(r.source(), r.commit(), r.products(), r.queries(), r.alpha(), r.rate(), r.mix(),
                r.seed(), r.warmup(), r.measured(), rows));
        assertEquals(Decision.Verdict.NO_VERDICT, Decision.decide(runs).verdict());
    }

    @Test
    void runsOfOtherCellsAreIgnored() {
        List<Decision.Run> runs = new ArrayList<>(runs("abc1234", winning(8, 8)));
        runs.add(run("stress", 10_000, 0.6, 100, "CHURN", 1, "abc1234", LOSE));
        assertEquals(Decision.Verdict.GO, Decision.decide(runs).verdict());
    }
}
