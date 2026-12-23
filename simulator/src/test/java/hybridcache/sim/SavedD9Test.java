package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Product;
import hybridcache.core.Query;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * D9 is finished, and later work must not change it. These tests compare with values saved from the code of the
 * D9 runs: what a seed generates, and the report that the decision program writes for the 80 saved runs.
 */
class SavedD9Test {
    /** The expected values were computed with the code of the D9 runs, before D14 added old versions to the events. */
    @ParameterizedTest
    @CsvSource({
            "BALANCED, 3, 8ca4c4a2c1596406",
            "PRICE_HEAVY, 4, fe00395a28ad46aa",
            "CHURN, 5, 266004d712a51e15"})
    void aSeedStillGivesTheSameWorkload(ChangeMix mix, long seed, String expected) throws NoSuchAlgorithmException {
        Workload workload = new Workload(new WorkloadConfig(2_000, 200, 0.9, 100, mix, seed));
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (Product p : workload.startingCatalogue()) {
            add(sha, text(p));
        }
        for (Iterator<Event> it = workload.events(20_000); it.hasNext(); ) {
            switch (it.next()) {
                case Event.Read r -> add(sha, text(r.query()));
                case Event.Write w -> add(sha, switch (w.change()) {
                    case Change.Upsert u -> u.seq() + " upsert " + text(u.product());
                    case Change.Delete d -> d.seq() + " delete " + d.productId();
                });
            }
        }
        assertEquals(expected, HexFormat.of().formatHex(sha.digest()).substring(0, 16));
    }

    @Test
    void theD9ReportStaysTheSame() throws IOException {
        Path runs = Path.of("..", "runs", "m2");
        String report = Decision.report(Decision.decide(RunStore.load(runs.resolve("decision"))));
        String saved = Files.readString(runs.resolve("decision-report").resolve("decision.md"));
        assertEquals(List.of(saved.split("\\R")), List.of(report.split("\\R")));
    }

    private static void add(MessageDigest sha, String line) {
        sha.update((line + "\n").getBytes(StandardCharsets.UTF_8));
    }

    /** Terms are sorted, because the order inside a Set or Map differs between Java processes. */
    private static String text(Product p) {
        return p.id() + " " + new TreeMap<>(p.termCounts()) + " " + java.util.Arrays.toString(p.vector()) + " "
                + p.priceCents() + " " + p.category();
    }

    private static String text(Query q) {
        return q.key() + " " + new TreeSet<>(q.terms()) + " " + java.util.Arrays.toString(q.vector()) + " " + q.filter();
    }
}
