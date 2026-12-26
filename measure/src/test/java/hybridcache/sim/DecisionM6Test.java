package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * D19, check b: the decision program on made-up results, written before any real result existed. Every number here is
 * invented to test one rule of D19, section 1.
 */
class DecisionM6Test {
    static final long M = 200_000;

    /** A made-up run whose rows can be changed. Defaults: small-only clearly wins C1 and C2. */
    static final class Fake {
        final Map<String, String> cell = new HashMap<>();
        final Map<String, long[]> rows = new LinkedHashMap<>(); // reads, stale, searches, entries
        String commit = "abc1234";

        Fake(double alpha, int rate, String mix, long seed) {
            cell.put("alpha", String.valueOf(alpha));
            cell.put("rate", String.valueOf(rate));
            cell.put("mix", mix);
            cell.put("seed", String.valueOf(seed));
            cell.put("products", "100000");
            cell.put("queries", "5000");
            cell.put("warmup", "20000");
            cell.put("measured", String.valueOf(M));
            cell.put("epochChanges", "10000");
            cell.put("epochAtStart", "1");
            cell.put("epochAtEnd", "1");
            cell.put("checkedReads", "4180"); // the checks of D19: 2,000 + 2,200 - 20 counted twice
            rows.put("no-cache", new long[] {M, 0, 2 * M, 0});
            int i = 0;
            for (long ttl : Strategies.TTL_SWEEP) {
                // Longer TTL: fewer searches and more stale answers. ttl-10 has 0.95% stale reads, ttl-20 has 1.5%.
                long stale = ttl <= 10 ? ttl * 190 : 3_000 + ttl;
                rows.put("ttl-" + ttl, new long[] {M, stale, 300_000 - 10_000L * i, 0});
                i++;
            }
            rows.put("delete-affected", new long[] {M, 0, 200_000, 1_000});
            rows.put("small-only", new long[] {M, 0, 100_000, 1_500});
        }

        Fake set(String strategy, int field, long value) {
            rows.get(strategy)[field] = value;
            return this;
        }

        DecisionM6.Run run() {
            Map<String, DecisionM6.Row> r = new LinkedHashMap<>();
            rows.forEach((name, v) -> r.put(name, new DecisionM6.Row(name, v[0], v[1], v[2], v[3])));
            return new DecisionM6.Run(cell.get("alpha") + "-" + cell.get("rate") + "-" + cell.get("mix") + "-" + cell.get("seed"), commit,
                    Map.copyOf(cell), r);
        }

        /** As M6Cell writes them: one JSON line per strategy, the cell fields in every line. */
        List<String> lines() {
            List<String> out = new ArrayList<>();
            rows.forEach((name, v) -> {
                StringBuilder sb = new StringBuilder("{");
                cell.forEach((k, value) -> sb.append('"').append(k).append("\":").append(k.equals("mix") ? "\"" + value + "\"" : value)
                        .append(','));
                sb.append(String.format("\"strategy\":\"%s\",\"reads\":%d,\"staleReads\":%d,\"listSearches\":%d,\"endEntries\":%d}", name,
                        v[0], v[1], v[2], v[3]));
                out.add(sb.toString());
            });
            return out;
        }
    }

    /** 8 cells × seeds 501 to 505; {@code change} may alter each made-up run. */
    static List<Fake> all(Consumer<Fake> change) {
        List<Fake> out = new ArrayList<>();
        for (long seed : M6Cell.SEEDS) {
            for (double alpha : M6Cell.ALPHAS) {
                for (int rate : M6Cell.RATES) {
                    for (String mix : M6Cell.MIXES) {
                        Fake f = new Fake(alpha, rate, mix, seed);
                        change.accept(f);
                        out.add(f);
                    }
                }
            }
        }
        return out;
    }

    static DecisionM6.Verdict decide(List<Fake> fakes) {
        return DecisionM6.decide(fakes.stream().map(Fake::run).toList());
    }

    static boolean inCell(Fake f, int index) {
        int i = 0;
        for (double alpha : M6Cell.ALPHAS) {
            for (int rate : M6Cell.RATES) {
                for (String mix : M6Cell.MIXES) {
                    if (i++ == index) {
                        return f.cell.get("alpha").equals(String.valueOf(alpha)) && f.cell.get("rate").equals(String.valueOf(rate))
                                && f.cell.get("mix").equals(mix);
                    }
                }
            }
        }
        return false;
    }

    @Test
    void allCellsWinAndTheClaimHolds() {
        DecisionM6.Verdict v = decide(all(f -> { }));
        assertEquals(DecisionM6.Outcome.HOLDS, v.outcome(), v.problems().toString());
        assertEquals(8, v.winning());
        // The best TTL is ttl-10: the longest with a median stale rate of at most 1%, and the fewest searches among those.
        assertEquals("ttl-10", v.cells().getFirst().bestTtl());
    }

    @Test
    void theOutcomeFollowsTheNumberOfWinningCells() {
        for (int wins = 0; wins <= 8; wins++) {
            int w = wins;
            // small-only loses C2 in the cells from index w on: as many searches as delete-affected.
            List<Fake> fakes = all(f -> {
                for (int cell = w; cell < 8; cell++) {
                    if (inCell(f, cell)) {
                        f.set("small-only", 2, 200_000);
                    }
                }
            });
            DecisionM6.Verdict v = decide(fakes);
            assertEquals(w, v.winning());
            DecisionM6.Outcome expected = w >= 4 ? DecisionM6.Outcome.HOLDS : w >= 1 ? DecisionM6.Outcome.NARROWED : DecisionM6.Outcome.WITHDRAWN;
            assertEquals(expected, v.outcome(), w + " winning cells");
        }
    }

    @Test
    void equalityMeetsTheLimitAndOneMoreSearchDoesNot() {
        // No entries, so no epoch addition: small-only 140,000 = 0.70 × 200,000 (delete-affected), and best TTL 200,000.
        Consumer<Fake> base = f -> {
            f.set("small-only", 3, 0).set("delete-affected", 3, 0);
            for (long ttl : Strategies.TTL_SWEEP) {
                f.set("ttl-" + ttl, 2, 200_000);
            }
        };
        DecisionM6.Verdict equal = decide(all(base.andThen(f -> f.set("small-only", 2, 140_000))));
        assertEquals(8, equal.winning());
        DecisionM6.Verdict over = decide(all(base.andThen(f -> f.set("small-only", 2, 140_001))));
        assertEquals(0, over.winning());
        assertEquals(DecisionM6.Outcome.WITHDRAWN, over.outcome());
    }

    @Test
    void theEpochAdditionIsCountedAndCanDecide() {
        // Rate 10, 1,500 entries: 2 × 1,500 × 10 / 10,000 = 3 searches per 1,000 requests, 600 over 200,000 requests.
        DecisionM6.Run r = new Fake(0.9, 10, "BALANCED", 501).run();
        assertEquals(DecisionM6.SCALE * (100_000 + 600), DecisionM6.withEpochs(r, "small-only"));
        // Rate 1, 1,000 entries: 40 searches.
        DecisionM6.Run r1 = new Fake(0.9, 1, "BALANCED", 501).run();
        assertEquals(DecisionM6.SCALE * (200_000 + 40), DecisionM6.withEpochs(r1, "delete-affected"));
        // Without the addition small-only is exactly at the limit; the addition pushes it over: the cell loses.
        DecisionM6.Verdict v = decide(all(f -> f.set("small-only", 2, 140_000).set("delete-affected", 3, 0)));
        for (DecisionM6.CellResult c : v.cells()) {
            assertTrue(c.c2Plain(), c.cell());
            assertFalse(c.c2(), c.cell());
        }
        assertEquals(0, v.winning());
        assertEquals(8, v.winningPlain());
        // A fractional addition: 1 entry at rate 1 adds 0.04 searches, still enough to break equality.
        DecisionM6.Verdict tiny = decide(all(f -> f.set("small-only", 2, 140_000).set("small-only", 3, 1).set("delete-affected", 3, 0)));
        assertEquals(0, tiny.winning());
    }

    @Test
    void theStaleLimitIsOnePercentOfTheMedianAndEqualityQualifies() {
        // ttl-20 at exactly 1% (2,000 of 200,000 reads) qualifies and has fewer searches than ttl-10.
        DecisionM6.Verdict v = decide(all(f -> f.set("ttl-20", 1, 2_000)));
        assertEquals("ttl-20", v.cells().getFirst().bestTtl());
        DecisionM6.Verdict over = decide(all(f -> f.set("ttl-20", 1, 2_001)));
        assertEquals("ttl-10", over.cells().getFirst().bestTtl());
    }

    @Test
    void theMedianOfTheFiveSeedsDecidesNotOneSeed() {
        // ttl-20 qualifies in seeds 501 and 502 only: its median stale rate is over 1%.
        DecisionM6.Verdict two = decide(all(f -> {
            if (f.cell.get("seed").equals("501") || f.cell.get("seed").equals("502")) {
                f.set("ttl-20", 1, 100);
            }
        }));
        assertEquals("ttl-10", two.cells().getFirst().bestTtl());
        // In three seeds: the median qualifies.
        DecisionM6.Verdict three = decide(all(f -> {
            if (!f.cell.get("seed").equals("504") && !f.cell.get("seed").equals("505")) {
                f.set("ttl-20", 1, 100);
            }
        }));
        assertEquals("ttl-20", three.cells().getFirst().bestTtl());
        assertEquals(5, DecisionM6.median(new long[] {9, 1, 5, 7, 2}));
    }

    @Test
    void aTieGoesToTheSmallerTtl() {
        DecisionM6.Verdict v = decide(all(f -> f.set("ttl-5", 2, 210_000).set("ttl-10", 2, 210_000)));
        assertEquals("ttl-5", v.cells().getFirst().bestTtl());
    }

    @Test
    void c1ComparesWithTheBestTtlNotWithNoCache() {
        // ttl-10 needs 120,000 searches; small-only 100,000 is not 30% fewer, although it is far below no cache.
        DecisionM6.Verdict v = decide(all(f -> f.set("ttl-10", 2, 120_000).set("small-only", 3, 0)));
        assertEquals("ttl-10", v.cells().getFirst().bestTtl());
        assertFalse(v.cells().getFirst().c1());
        assertEquals(0, v.winning());
        DecisionM6.Verdict ok = decide(all(f -> f.set("ttl-10", 2, 150_000).set("small-only", 2, 105_000).set("small-only", 3, 0)));
        assertTrue(ok.cells().getFirst().c1());
    }

    @Test
    void withoutAQualifyingTtlC1ComparesWithNoCache() {
        // Every TTL is stale in 5% of reads; no cache does 400,000 searches; small-only must be at most 280,000.
        Consumer<Fake> stale = f -> {
            for (long ttl : Strategies.TTL_SWEEP) {
                f.set("ttl-" + ttl, 1, 10_000).set("ttl-" + ttl, 2, 1);
            }
            f.set("delete-affected", 2, 1_000_000).set("small-only", 3, 0).set("delete-affected", 3, 0);
        };
        DecisionM6.Verdict win = decide(all(stale.andThen(f -> f.set("small-only", 2, 280_000))));
        assertEquals("none (no-cache)", win.cells().getFirst().bestTtl());
        assertEquals(8, win.winning());
        DecisionM6.Verdict lose = decide(all(stale.andThen(f -> f.set("small-only", 2, 280_001))));
        assertEquals(0, lose.winning());
    }

    @Test
    void missingDuplicatedOrWrongRunsGiveNoVerdict() {
        List<Fake> fakes = all(f -> { });
        fakes.removeLast();
        assertNoVerdict(fakes, "39 runs");

        List<Fake> dup = all(f -> { });
        dup.set(39, new Fake(0.9, 1, "BALANCED", 501));
        assertNoVerdict(dup, "duplicate");

        assertNoVerdict(all(f -> f.commit = f.cell.get("seed").equals("503") ? "def5678" : f.commit), "different commits");
        assertNoVerdict(all(f -> f.commit = "abc1234-dirty"), "committed");
        assertNoVerdict(all(f -> f.cell.put("measured", "199999")), "measured");
        assertNoVerdict(all(f -> f.cell.put("products", "10000")), "products");
        assertNoVerdict(all(f -> f.cell.put("epochChanges", "1000")), "epochChanges");
        assertNoVerdict(all(f -> f.cell.put("epochAtEnd", "2")), "epoch ended");
        assertNoVerdict(all(f -> f.cell.put("checkedReads", "1999")), "checked at 1999 reads, not 4180");
        assertNoVerdict(all(f -> f.cell.put("checkedReads", "4181")), "not 4180");
        assertNoVerdict(all(f -> f.cell.put("seed", f.cell.get("seed").equals("505") ? "500" : f.cell.get("seed"))), "is not a cell and result seed of D19");
        assertNoVerdict(all(f -> f.set("small-only", 1, 1)), "stale answers");
        assertNoVerdict(all(f -> f.set("delete-affected", 1, 3)), "stale answers");
        assertNoVerdict(all(f -> f.set("no-cache", 1, 1)), "stale answers");
        assertNoVerdict(all(f -> f.set("ttl-50", 0, M - 1)), "reads, not");
        assertNoVerdict(all(f -> f.rows.remove("ttl-100000")), "strategies");
        assertNoVerdict(all(f -> f.rows.put("shrink", new long[] {M, 0, 1, 1})), "strategies");
    }

    static void assertNoVerdict(List<Fake> fakes, String reason) {
        DecisionM6.Verdict v = decide(fakes);
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome(), reason);
        assertTrue(v.problems().stream().anyMatch(p -> p.contains(reason)), reason + " not in " + v.problems());
        assertTrue(DecisionM6.report(v).contains("NO_VERDICT"));
    }

    @Test
    void runFoldersAreReadAsM6CellWritesThem(@TempDir Path root) throws IOException {
        List<Fake> fakes = all(f -> { });
        for (Fake f : fakes) {
            RunStore.writeAtomically(root.resolve(f.run().source()), f.lines(), "{\"commit\":\"" + f.commit + "\"}");
        }
        Files.createDirectories(root.resolve("unfinished-run")); // no results: not complete, not read
        List<DecisionM6.Run> runs = DecisionM6.load(root);
        assertEquals(40, runs.size());
        DecisionM6.Verdict v = DecisionM6.decide(runs);
        assertEquals(DecisionM6.Outcome.HOLDS, v.outcome(), v.problems().toString());
        String report = DecisionM6.report(v);
        assertTrue(report.contains("Winning cells: 8 of 8"), report);
        // Per 1,000 requests: no cache 2 × 1,000 = 2,000; small-only 500 plus the epoch addition 2 × 1,500 × 1 / 10,000 = 0.3.
        assertTrue(report.contains("alpha 0.9, rate 1, BALANCED: no cache 2000.000"), report);
        assertTrue(report.contains("small-only 500.300 (500.000)"), report);
        String details = DecisionM6.details(runs);
        assertTrue(details.contains("  small-only: 500.000 [500.000-500.000]; 0.0000%"), details);
        assertTrue(details.contains("  ttl-10: 1350.000 [1350.000-1350.000]; 0.9500%"), details);
    }

    @Test
    void theChecksOfD19AreCountedReadByRead() {
        assertEquals(4_180, DecisionM6.expectedCheckedReads());
    }

    @Test
    void aHelperFailureFileInTheFolderIsNoVerdict(@TempDir Path root) throws IOException {
        List<Fake> fakes = all(f -> { });
        for (Fake f : fakes) {
            RunStore.writeAtomically(root.resolve(f.run().source()), f.lines(), "{\"commit\":\"" + f.commit + "\"}");
        }
        assertEquals(List.of(), DecisionM6.folderProblems(root));
        Files.writeString(root.resolve("HELPER-FAILURE-p100000-a0.9-r1-BALANCED-s501.txt"), "a difference");
        DecisionM6.Verdict v = DecisionM6.decide(DecisionM6.load(root), DecisionM6.folderProblems(root));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome());
        assertTrue(v.problems().getFirst().startsWith("helper failure"), v.problems().toString());
    }

    @Test
    void aRowSeenTwiceInOneRunIsNoVerdict(@TempDir Path root) throws IOException {
        List<Fake> fakes = all(f -> { });
        for (Fake f : fakes) {
            List<String> lines = new ArrayList<>(f.lines());
            if (f == fakes.getFirst()) {
                lines.add(lines.getLast());
            }
            RunStore.writeAtomically(root.resolve(f.run().source()), lines, "{\"commit\":\"" + f.commit + "\"}");
        }
        DecisionM6.Verdict v = DecisionM6.decide(DecisionM6.load(root));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome());
    }
}
