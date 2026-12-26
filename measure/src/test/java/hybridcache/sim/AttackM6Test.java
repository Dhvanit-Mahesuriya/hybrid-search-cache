package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.search.EsciTraffic;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.ShopProduct;
import hybridcache.search.TextAnalysis;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Attack on the M6 claims (helper and counting), by a separate reviewer. A test that fails shows a break; a test that
 * passes is evidence that the claim held at that point.
 */
class AttackM6Test {

    // ------------------------------------------------------------------ DecisionM6: the no-verdict checks

    private static DecisionM6.Verdict decide(List<DecisionM6Test.Fake> fakes) {
        return DecisionM6Test.decide(fakes);
    }

    /** BREAK? All 40 runs made with rate 2 in place of rate 1 (wrong settings): D19 has only rates 1 and 10. */
    @Test
    void runsWithAWrongRateGiveNoVerdict() {
        DecisionM6.Verdict v = decide(DecisionM6Test.all(f -> {
            if (f.cell.get("rate").equals("1")) {
                f.cell.put("rate", "2");
            }
        }));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome(), "decided " + v.outcome() + " on runs with rate 2");
    }

    /** BREAK? All runs of alpha 0.9 made with alpha 0.5. */
    @Test
    void runsWithAWrongAlphaGiveNoVerdict() {
        DecisionM6.Verdict v = decide(DecisionM6Test.all(f -> {
            if (f.cell.get("alpha").equals("0.9")) {
                f.cell.put("alpha", "0.5");
            }
        }));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome(), "decided " + v.outcome() + " on runs with alpha 0.5");
    }

    /** BREAK? All PRICE_HEAVY runs made with another mix name. */
    @Test
    void runsWithAWrongMixGiveNoVerdict() {
        DecisionM6.Verdict v = decide(DecisionM6Test.all(f -> {
            if (f.cell.get("mix").equals("PRICE_HEAVY")) {
                f.cell.put("mix", "INSERT_HEAVY");
            }
        }));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome(), "decided " + v.outcome() + " on runs with mix INSERT_HEAVY");
    }

    /**
     * BREAK? A run made without the D19 rule "check every read of the first 2,000 measured reads" (checkAllFirst = 0)
     * records 2,200 checked reads (every 100th of 220,000 reads, warm-up included; see the schedule test below), which is
     * not below 2,000, so it passes. With the rule it records 4,180.
     */
    @Test
    void aRunWithoutTheFirst2000ChecksGivesNoVerdict() {
        DecisionM6.Verdict v = decide(DecisionM6Test.all(f -> f.cell.put("checkedReads", "2200")));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome(), "decided " + v.outcome() + " on runs checked only at every 100th read");
    }

    /** BREAK? Seed 505 of one cell missing, seed 501 there twice, the second written "0501": the doubled run is not seen. */
    @Test
    void aDoubledRunWithAnotherSpellingOfTheSeedGivesNoVerdict() {
        DecisionM6.Verdict v = decide(DecisionM6Test.all(f -> {
            if (DecisionM6Test.inCell(f, 0) && f.cell.get("seed").equals("505")) {
                f.cell.put("seed", "0501");
            }
        }));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome(), "decided " + v.outcome() + " with seed 501 twice and 505 missing");
    }

    /** A run without its rate field should give "no verdict", not an exception. */
    @Test
    void aRunWithoutARateFieldGivesNoVerdictAndDoesNotThrow() {
        List<DecisionM6Test.Fake> fakes = DecisionM6Test.all(f -> {
            if (DecisionM6Test.inCell(f, 0)) {
                f.cell.remove("rate");
            }
        });
        DecisionM6.Verdict v = assertDoesNotThrow(() -> decide(fakes));
        assertEquals(DecisionM6.Outcome.NO_VERDICT, v.outcome());
    }

    /** Held: the 0.70 limit with the epoch addition is exact where a double would round (2·E·r·M is 0.04 searches). */
    @Test
    void theLimitIsExactWithATinyEpochAddition() {
        // against = best TTL ttl-10 (300,000 - 30,000 = 270,000 searches). 0.7 × 270,000 = 189,000.
        DecisionM6.Verdict v = decide(DecisionM6Test.all(f -> f.set("small-only", 2, 189_000).set("small-only", 3, 0)
                .set("delete-affected", 2, 10_000_000)));
        assertEquals(DecisionM6.Outcome.HOLDS, v.outcome(), v.problems().toString());
        DecisionM6.Verdict w = decide(DecisionM6Test.all(f -> f.set("small-only", 2, 189_000).set("small-only", 3, 1)
                .set("delete-affected", 2, 10_000_000)));
        assertEquals(DecisionM6.Outcome.WITHDRAWN, w.outcome(), "one entry adds 2 × 1 × r / 10,000 > 0 and must break the equality");
    }

    // ------------------------------------------------------------------ M6Simulation: the check schedule and the warm-up

    /** Counts the checks and remembers at which reads they ran. */
    private static final class CountingFresh implements Fresh {
        final List<Long> checkedAt = new ArrayList<>();
        long reads = 0;

        @Override
        public List<Long> freshTopK(Query query, int depthL, int topK, int rrfK) {
            reads++;
            return List.of();
        }

        @Override
        public void checkAgainstFullSearch(Query query) {
            checkedAt.add(reads - 1);
        }

        @Override
        public boolean isShort(Query query) {
            return false;
        }
    }

    private static Iterator<Event> reads(long n) {
        Query q = new Query("q", Set.of("a"), new float[] {1, 0}, Filter.ANY);
        return new Iterator<>() {
            long served = 0;

            @Override
            public boolean hasNext() {
                return served < n;
            }

            @Override
            public Event next() {
                served++;
                return new Event.Read(q);
            }
        };
    }

    /** Held: the D19 schedule. With checkAllFirst 0 there are still 2,200 checks, which DecisionM6 accepts. */
    @Test
    void theCheckScheduleOfD19() {
        CountingFresh f = new CountingFresh();
        M6Simulation.run(f, D14.PARAMS, List.of(), reads(220_000), 20_000, 2_000, 100);
        assertEquals(4_180, f.checkedAt.size());
        for (long i = 20_000; i < 22_000; i++) {
            assertEquals(true, f.checkedAt.contains(i), "read " + i);
        }
        assertEquals(false, f.checkedAt.contains(19_998L));
        assertEquals(false, f.checkedAt.contains(22_000L));
        CountingFresh none = new CountingFresh();
        M6Simulation.run(none, D14.PARAMS, List.of(), reads(220_000), 20_000, 0, 100);
        assertEquals(2_200, none.checkedAt.size());
    }

    /** A strategy that counts nothing but its changes. */
    private static final class Counting implements Strategy {
        int changes = 0;

        @Override
        public String name() {
            return "counting";
        }

        @Override
        public List<Long> read(Query query, long now) {
            return List.of();
        }

        @Override
        public void change(Change change, Product before) {
            changes++;
        }

        @Override
        public long listSearches() {
            return 0;
        }

        @Override
        public long accountedBytes() {
            return 0;
        }

        @Override
        public long[] searchesByCause() {
            return new long[SearchCause.values().length];
        }

        @Override
        public int entries() {
            return 0;
        }
    }

    /**
     * BREAK? M6Traffic hands out a change before the read of the same request. The change of the first measured request
     * (read index = warmup) comes before the read that switches "measuring" on, so it is counted as warm-up.
     */
    // Checked after the attack: kept as it is. Simulation (D9, D14, frozen) counts the same way, M6SimulationTest requires
    // the two to agree, and the decision of D19 does not use this count. The change itself reaches the strategies.
    @Test
    void theChangeOfTheFirstMeasuredRequestIsCountedAsWarmUpAsInTheSimulator() {
        Query q = new Query("q", Set.of("a"), new float[] {1, 0}, Filter.ANY);
        List<Event> events = List.of(new Event.Read(q), new Event.Write(new Change.Delete(1, 7), null), new Event.Read(q));
        List<M6Simulation.Result> r = M6Simulation.run(new CountingFresh(), D14.PARAMS,
                List.of(new Simulation.Entrant(new Counting(), 0)), events.iterator(), 1, 0, 100);
        assertEquals(1, r.getFirst().base().reads());
        assertEquals(0, r.getFirst().base().changes(), "the change of measured request 1 is counted as warm-up, as in Simulation");
    }

    // ------------------------------------------------------------------ LuceneExact: targeted change sequences

    private static float[] unit(double angle) {
        return new float[] {(float) Math.cos(angle), (float) Math.sin(angle)};
    }

    private static final class Bench {
        final TextAnalysis analysis = new TextAnalysis();
        final LuceneCatalog catalog;
        final LuceneExact exact;
        final List<Query> queries = new ArrayList<>();

        Bench(List<ShopProduct> start, long changesPerEpoch, int memoDepth, int depthL) {
            catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, changesPerEpoch);
            long seq = 0;
            for (ShopProduct p : start) {
                catalog.upsert(++seq, p);
            }
            catalog.startEpoch();
            exact = new LuceneExact(catalog, analysis, memoDepth, depthL);
            queries.add(new Query("red", Set.of("red"), unit(0), Filter.ANY));
            queries.add(new Query("red shoe", Set.of("red", "shoe"), unit(0.3), Filter.ANY));
            queries.add(new Query("shoe 1000-2000", Set.of("shoe"), unit(1.0), new Filter(Filter.ANY_CATEGORY, 1_000, 2_000)));
            queries.add(new Query("red brand 2", Set.of("red"), unit(2.0), new Filter(2, Long.MIN_VALUE, Long.MAX_VALUE)));
            for (Query q : queries) {
                exact.freshTopK(q, depthL, 2, 60);
            }
        }

        void apply(EsciTraffic.Write w) {
            exact.apply(w);
            for (Query q : queries) {
                exact.search(q, ListKind.TEXT, 1);
                exact.search(q, ListKind.VECTOR, 1);
                exact.checkAgainstFullSearch(q);
            }
        }
    }

    private static List<ShopProduct> start() {
        List<ShopProduct> out = new ArrayList<>();
        out.add(new ShopProduct(10, "red shoe", unit(0), 1_000, 1));
        out.add(new ShopProduct(20, "red shoe", unit(0), 2_000, 2)); // ties with 10 in every list
        out.add(new ShopProduct(30, "red red hat", unit(0.5), 1_500, 2));
        out.add(new ShopProduct(40, "blue shoe shoe", unit(1.0), 2_001, 0));
        out.add(new ShopProduct(50, "red", unit(2.0), 999, 2));
        return out;
    }

    /** Held: ties at the last place, a price that crosses each inclusive bound, a vector-only and a text-only change. */
    @Test
    void tiesBoundsAndSingleListChanges() {
        Bench b = new Bench(start(), Long.MAX_VALUE, 3, 2);
        b.apply(new EsciTraffic.Write(5, null, new ShopProduct(5, "red shoe", unit(0), 1_000, 1))); // ties 10 and 20, lower ID
        b.apply(new EsciTraffic.Write(25, null, new ShopProduct(25, "red shoe", unit(0), 1_000, 1))); // ties, between them
        b.apply(new EsciTraffic.Write(40, null, new ShopProduct(40, "blue shoe shoe", unit(1.0), 2_000, 0))); // enters 1000-2000
        b.apply(new EsciTraffic.Write(50, null, new ShopProduct(50, "red", unit(2.0), 1_000, 2))); // to the lower bound
        b.apply(new EsciTraffic.Write(30, null, new ShopProduct(30, "red red hat", unit(0.0), 1_500, 2))); // vector only
        b.apply(new EsciTraffic.Write(20, null, new ShopProduct(20, "red red red shoe", unit(0), 2_000, 2))); // text only
        b.apply(new EsciTraffic.Write(40, null, new ShopProduct(40, "blue shoe shoe", unit(1.0), 2_001, 0))); // leaves again
        b.apply(new EsciTraffic.Write(10, null, new ShopProduct(10, "red shoe", unit(0), 1_000, 2))); // brand only
    }

    /** Held: deletes of products in and not in a list, and an ID that comes back with other content. */
    @Test
    void deletesAndAReusedId() {
        Bench b = new Bench(start(), Long.MAX_VALUE, 3, 2);
        b.apply(new EsciTraffic.Write(999, null, null)); // never existed
        b.apply(new EsciTraffic.Write(40, null, null)); // not in most lists
        b.apply(new EsciTraffic.Write(10, null, null)); // first place
        b.apply(new EsciTraffic.Write(10, null, new ShopProduct(10, "hat", unit(3.0), 5_000, 0))); // back, matches nothing of before
        b.apply(new EsciTraffic.Write(10, null, null));
        b.apply(new EsciTraffic.Write(10, null, new ShopProduct(10, "red shoe", unit(0), 1_000, 1))); // back as it was
    }

    /** Held: a new epoch inside the sequence clears every kept list (scores of two epochs are never mixed). */
    @Test
    void aNewEpochInsideTheSequence() {
        Bench b = new Bench(start(), 2, 3, 2);
        b.apply(new EsciTraffic.Write(60, null, new ShopProduct(60, "red red red red", unit(0.1), 1_200, 2)));
        b.apply(new EsciTraffic.Write(61, null, new ShopProduct(61, "red", unit(0.2), 1_200, 2))); // epoch 2 starts here
        b.apply(new EsciTraffic.Write(30, null, null));
        assertEquals(2, b.catalog.epoch());
    }

    /** Held: a deeper search than the memo depth, then a change, then the check of that deeper list. */
    @Test
    void aDeeperSearchThanTheMemoDepth() {
        Bench b = new Bench(start(), Long.MAX_VALUE, 3, 2);
        Query q = b.queries.getFirst();
        List<ScoredId> deep = b.exact.search(q, ListKind.VECTOR, 5);
        assertEquals(5, deep.size());
        b.apply(new EsciTraffic.Write(50, null, new ShopProduct(50, "red", unit(1.5), 999, 2)));
        b.exact.checkAgainstFullSearch(q);
    }

    /** Held: the counters. */
    @Test
    void theCounters() {
        Bench b = new Bench(start(), Long.MAX_VALUE, 3, 2);
        long computed = b.exact.computedSearches();
        assertEquals(8, computed); // 4 queries × 2 lists
        b.exact.checkAgainstFullSearch(b.queries.getFirst());
        assertEquals(1, b.exact.checkedReads());
        assertEquals(2, b.exact.checkSearches());
        assertEquals(computed, b.exact.computedSearches());
        b.exact.freshTopK(b.queries.getFirst(), 2, 2, 60); // kept: no search
        assertEquals(computed, b.exact.computedSearches());
        b.exact.apply(new EsciTraffic.Write(5, null, new ShopProduct(5, "red", unit(0), 1_000, 1))); // alters "red" lists
        b.exact.freshTopK(b.queries.getFirst(), 2, 2, 60);
        assertEquals(computed + 2, b.exact.computedSearches());
    }

    /** Held: the stale test hook is caught by the check. */
    @Test
    void aStaleKeptListIsCaught() {
        Bench b = new Bench(start(), Long.MAX_VALUE, 3, 2);
        b.exact.applyLeavingMemoStaleForTest(new EsciTraffic.Write(5, null, new ShopProduct(5, "red", unit(0), 1_000, 1)));
        assertThrows(HelperDifference.class, () -> b.exact.checkAgainstFullSearch(b.queries.getFirst()));
    }

    // ------------------------------------------------------------------ FixedCopy.verify

    private static Path copyWithManifest(Path home, String... extraLines) throws IOException {
        Files.createDirectories(home.resolve("lib"));
        Files.writeString(home.resolve("lib/measure.jar"), "measure classes");
        Files.writeString(home.resolve("lib/lucene-core.jar"), "lucene classes");
        StringBuilder m = new StringBuilder("commit abc1234\n");
        m.append("sha256 ").append(FixedCopy.sha256(home.resolve("lib/lucene-core.jar"))).append(" lucene-core.jar\n");
        m.append("sha256 ").append(FixedCopy.sha256(home.resolve("lib/measure.jar"))).append(" measure.jar\n");
        for (String line : extraLines) {
            m.append(line).append("\n");
        }
        Files.writeString(home.resolve(FixedCopy.MANIFEST), m.toString());
        return home;
    }

    /** Held: a jar renamed only in upper/lower case is refused. */
    @Test
    void aJarRenamedInCaseIsRefused(@TempDir Path home) throws IOException {
        copyWithManifest(home);
        assertEquals("abc1234", FixedCopy.verify(home, "abc1234"));
        Files.move(home.resolve("lib/measure.jar"), home.resolve("lib/tmp.jar"));
        Files.move(home.resolve("lib/tmp.jar"), home.resolve("lib/Measure.jar"));
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234"));
    }

    /** Held: a manifest line for a file that is not there, and a folder in lib, are refused. */
    @Test
    void aListedButAbsentFileOrAFolderInLibIsRefused(@TempDir Path home) throws IOException {
        copyWithManifest(home, "sha256 00 gone.jar");
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234"));
        copyWithManifest(home);
        Files.createDirectories(home.resolve("lib/classes"));
        assertThrows(RuntimeException.class, () -> FixedCopy.verify(home, "abc1234"));
    }

    /** Held: a commit line with something after the commit, or an upper-case "-DIRTY" that differs from the expected. */
    @Test
    void anotherCommitLineIsRefused(@TempDir Path home) throws IOException {
        copyWithManifest(home);
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc"));
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "ABC1234"));
    }

    /**
     * BREAK? The manifest lists measure.jar twice: first with a wrong hash, then with the right one. The later line
     * silently replaces the earlier one (TreeMap.put), so a manifest that contradicts itself is accepted.
     */
    @Test
    void aManifestThatListsAJarTwiceIsRefused(@TempDir Path home) throws IOException {
        Files.createDirectories(home.resolve("lib"));
        Files.writeString(home.resolve("lib/measure.jar"), "measure classes");
        String good = FixedCopy.sha256(home.resolve("lib/measure.jar"));
        Files.writeString(home.resolve(FixedCopy.MANIFEST), "commit abc1234\nsha256 " + "0".repeat(64) + " measure.jar\nsha256 " + good
                + " measure.jar\n");
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234"));
    }
}
