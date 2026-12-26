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

    static Map<String, Map<String, String>> rows(List<String> lines) {
        Map<String, Map<String, String>> rows = new HashMap<>();
        for (String line : lines) {
            Map<String, String> f = RunStore.fields(line);
            rows.put(f.get("strategy"), f);
        }
        return rows;
    }
}
