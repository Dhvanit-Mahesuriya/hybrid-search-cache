package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.search.EsciData;
import hybridcache.search.EsciTraffic;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.ShopProduct;
import hybridcache.search.TextAnalysis;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * D19, check a: on 10,000 real ESCI products, the helper's kept lists equal a full Lucene search at every read of the
 * run, with the whole line-up of M6. The rate of changes is far above that of the runs, so that many lists are
 * altered. Needs the files in ../data (not in Git): {@code ./gradlew :measure:esciTest}.
 *
 * <p>The seeds are 600 and up: never a result seed of D19 (501 to 505) or the timing seed (500).
 */
@Tag("esci")
class EsciExactTest {
    private static EsciData data;

    @BeforeAll
    static void load() throws IOException {
        data = EsciData.load(Path.of(System.getProperty("esci.data", "../../data")), new TextAnalysis());
    }

    @ParameterizedTest
    @CsvSource({"0.9, 50, BALANCED, 601", "1.2, 50, PRICE_HEAVY, 602", "0.9, 200, PRICE_HEAVY, 603"})
    void theHelperEqualsAFullSearchAtEveryRead(double alpha, int rate, String mix, long seed) throws IOException {
        int warmup = 1_000;
        int measured = 9_000;
        M6Cell.Config c = new M6Cell.Config(10_000, alpha, rate, mix, seed, warmup, measured, 10_000, Integer.MAX_VALUE);
        M6Cell.Output out = M6Cell.run(data, c, new ByteBuffersDirectory()); // throws HelperDifference on one difference
        Map<String, Map<String, String>> rows = rows(out.results());
        Map<String, String> any = rows.get("no-cache");
        // Every measured read was checked, and every 100th read of the warm-up.
        assertEquals(measured + warmup / 100, Long.parseLong(any.get("checkedReads")), out.results().getFirst());
        assertEquals(any.get("epochAtStart"), any.get("epochAtEnd"), "no epoch may end in this test");
        assertTrue(Long.parseLong(any.get("changesInRun")) > (long) rate * (warmup + measured) / 1000 / 2, "too few changes");
        for (String exact : DecisionM6.EXACT) {
            assertEquals("0", rows.get(exact).get("staleReads"), exact + " gave stale answers");
            assertEquals(String.valueOf(measured), rows.get(exact).get("reads"));
        }
        assertEquals(DecisionM6.expectedStrategies().size(), rows.size());
        // The catalogue and filters of D16 (seed 402): the counts of ../data/facts-10000.txt, saved in M3.
        assertEquals("3207", any.get("filteredQueries"));
        assertEquals("2885", any.get("shortFilteredTextAtStart"));
        // Short lists exist among the real queries with filters, so the count of D19, section 2 is not empty.
        assertTrue(Long.parseLong(any.get("shortReads")) > 0, "no short query was read");
        System.out.println("ESCI check, " + c.runName() + ": " + any.get("checkedReads") + " reads checked, " + any.get("changesInRun")
                + " changes, short reads " + any.get("shortReads") + ", small-only searches " + rows.get("small-only").get("listSearches")
                + ", delete-affected " + rows.get("delete-affected").get("listSearches"));
    }

    /**
     * With an epoch of 300 changes, epochs end inside the run; the helper must still equal a full search at every read.
     * Only no cache runs here: small entries only stops a run in which an epoch ends (SmallOnlyCache), which is how
     * D19's "no epoch ends inside a run" is also enforced by the code.
     */
    @ParameterizedTest
    @CsvSource({"0.9, 200, BALANCED, 604"})
    void theHelperStaysExactAcrossEpochs(double alpha, int rate, String mix, long seed) {
        TextAnalysis analysis = new TextAnalysis();
        EsciTraffic traffic = EsciTraffic.open(data, 10_000, mix, M6Traffic.changeSeed(seed));
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, 300)) {
            long seq = 0;
            for (ShopProduct p : traffic.startingProducts()) {
                catalog.upsert(++seq, p);
            }
            catalog.startEpoch();
            long epochAtStart = catalog.epoch();
            LuceneExact exact = new LuceneExact(catalog, analysis, D14.PARAMS.capacityD() + 1, D14.PARAMS.depthL());
            M6Traffic events = new M6Traffic(traffic, exact, analysis, alpha, rate, seed, 5_000);
            List<M6Simulation.Result> r = M6Simulation.run(exact, D14.PARAMS,
                    List.of(new Simulation.Entrant(new NoCache(D14.PARAMS, exact), 0)), events, 0, Integer.MAX_VALUE, 100);
            assertEquals(5_000, r.getFirst().base().reads());
            assertEquals(5_000, exact.checkedReads());
            assertTrue(catalog.epoch() > epochAtStart + 1, "fewer than two epochs ended: " + events.changes() + " changes");
        }
    }

    /** The counted numbers of a run, without the measured times. */
    static List<String> counted(List<String> lines) {
        return lines.stream().map(l -> l.replaceAll("\"(read|change)(NanosMean|P50|P95|P99)\":[0-9.]+,?", "")).toList();
    }

    @org.junit.jupiter.api.Test
    void theSameSeedGivesTheSameCountsAndAnotherSeedOthers() throws IOException {
        M6Cell.Config c = new M6Cell.Config(10_000, 0.9, 50, "BALANCED", 605, 500, 3_000, 10_000, 100);
        List<String> first = counted(M6Cell.run(data, c, new ByteBuffersDirectory()).results());
        List<String> again = counted(M6Cell.run(data, c, new ByteBuffersDirectory()).results());
        assertEquals(first, again);
        M6Cell.Config other = new M6Cell.Config(10_000, 0.9, 50, "BALANCED", 606, 500, 3_000, 10_000, 100);
        List<String> second = counted(M6Cell.run(data, other, new ByteBuffersDirectory()).results());
        assertTrue(!first.getLast().equals(second.getLast()), "seed 606 gave the counts of seed 605");
    }

    /** The traffic of D9: a change before a request with probability rate / 1,000; Zipf popularity, its order per seed. */
    @org.junit.jupiter.api.Test
    void theTrafficIsThatOfD9() {
        TextAnalysis analysis = new TextAnalysis();
        Map<Long, Map<String, Integer>> readsBySeed = new HashMap<>();
        for (long seed : new long[] {607, 608}) {
            for (double alpha : new double[] {0.9, 1.2}) {
                EsciTraffic traffic = EsciTraffic.open(data, 10_000, "BALANCED", M6Traffic.changeSeed(seed));
                try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, 10_000)) {
                    long seq = 0;
                    for (ShopProduct p : traffic.startingProducts()) {
                        catalog.upsert(++seq, p);
                    }
                    catalog.startEpoch();
                    LuceneExact exact = new LuceneExact(catalog, analysis, 111, 100);
                    M6Traffic events = new M6Traffic(traffic, exact, analysis, alpha, 50, seed, 20_000);
                    Map<String, Integer> reads = new HashMap<>();
                    int requests = 0;
                    while (events.hasNext()) {
                        if (events.next() instanceof Event.Read r) {
                            reads.merge(r.query().key(), 1, Integer::sum);
                            requests++;
                        }
                    }
                    assertEquals(20_000, requests);
                    // Binomial(20,000, 0.05): mean 1,000, standard deviation 31.
                    assertTrue(events.changes() > 850 && events.changes() < 1_150, events.changes() + " changes");
                    assertEquals(events.changes(), catalog.seq() - traffic.startingProducts().size());
                    int top = reads.values().stream().mapToInt(Integer::intValue).max().orElseThrow();
                    // Zipf over 5,000 queries: the most popular query has about 1 / H(5,000, alpha) of the reads.
                    double expected = alpha == 0.9 ? 20_000 / 14.0 : 20_000 / 4.68;
                    assertTrue(top > expected * 0.8 && top < expected * 1.2, "alpha " + alpha + ": top query read " + top + " times");
                    if (alpha == 0.9) {
                        readsBySeed.put(seed, reads);
                    }
                }
            }
        }
        String top607 = top(readsBySeed.get(607L));
        assertTrue(!top607.equals(top(readsBySeed.get(608L))), "the order of popularity does not depend on the seed");
    }

    /** The change mix of D9: inserts, deletes, price changes in percent; the rest are text changes. */
    @org.junit.jupiter.params.ParameterizedTest
    @CsvSource({"BALANCED, 25, 25, 40", "PRICE_HEAVY, 10, 10, 75"})
    void theChangeMixIsThatOfD9(String mix, int insert, int delete, int price) {
        EsciTraffic traffic = EsciTraffic.open(data, 10_000, mix, M6Traffic.changeSeed(609));
        int n = 8_000;
        int[] counts = new int[4];
        for (int i = 0; i < n; i++) {
            EsciTraffic.Write w = traffic.nextChange();
            int kind = w.before() == null ? 0 : w.after() == null ? 1 : w.before().text().equals(w.after().text()) ? 2 : 3;
            if (kind == 2) {
                assertTrue(w.before().priceCents() != w.after().priceCents() || w.before().category() == w.after().category());
            }
            counts[kind]++;
        }
        int[] expected = {insert, delete, price, 100 - insert - delete - price};
        for (int k = 0; k < 4; k++) {
            double share = 100.0 * counts[k] / n;
            assertTrue(Math.abs(share - expected[k]) < 2.5, mix + ": kind " + k + " has " + share + "%, not " + expected[k] + "%");
        }
    }

    static String top(Map<String, Integer> reads) {
        return reads.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
    }

    static Map<String, Map<String, String>> rows(List<String> lines) {
        Map<String, Map<String, String>> rows = new HashMap<>();
        for (String line : lines) {
            Map<String, String> f = RunStore.fields(line);
            rows.put(f.get("strategy"), f);
        }
        return rows;
    }
}
