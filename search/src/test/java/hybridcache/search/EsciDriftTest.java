package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.search.EpochDrift.Checkpoint;
import hybridcache.search.EpochDrift.Result;
import hybridcache.search.EpochDrift.ShopChange;
import hybridcache.search.EsciDrift.Cell;
import hybridcache.search.EsciDrift.Decision;
import hybridcache.search.EsciDrift.Outcome;
import hybridcache.search.SmallChanges.Mix;
import hybridcache.search.SmallChanges.NewTexts;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Decision B on ESCI: the outcome by the rules of D16, and the changes, on small invented files. */
class EsciDriftTest {
    @TempDir
    Path dir;

    private static Map<Cell, Integer> medians(int same, int newCollection) {
        Map<Cell, Integer> medians = new HashMap<>();
        EsciDrift.cells().forEach(c -> medians.put(c, c.newTexts() == NewTexts.SAME ? same : newCollection));
        return medians;
    }

    @Test
    void theThreeOutcomes() {
        assertEquals(new Decision(Outcome.NO_DANGER, 2_000), EsciDrift.decide(medians(5_000, 2_000)));
        assertEquals(new Decision(Outcome.NO_DANGER, 1_000), EsciDrift.decide(medians(1_000, 1_000)), "1,000 is enough");
        assertEquals(new Decision(Outcome.DANGER_ONLY_FOR_NEW_COLLECTIONS, 5_000), EsciDrift.decide(medians(5_000, 500)));
        assertEquals(new Decision(Outcome.DANGER, 0), EsciDrift.decide(medians(500, 10_000)));
    }

    @Test
    void oneCellIsEnoughToChangeTheOutcome() {
        for (Cell cell : EsciDrift.cells()) {
            Map<Cell, Integer> medians = medians(10_000, 10_000);
            medians.put(cell, 500);
            assertEquals(cell.newTexts() == NewTexts.SAME ? Outcome.DANGER : Outcome.DANGER_ONLY_FOR_NEW_COLLECTIONS,
                    EsciDrift.decide(medians).outcome(), cell.toString());
            medians.remove(cell);
            assertThrows(IllegalArgumentException.class, () -> EsciDrift.decide(medians));
        }
        assertEquals(8, EsciDrift.cells().size());
    }

    @Test
    void theMedianDecidesAndTheWorstIsReported() {
        Map<Cell, List<Result>> results = new HashMap<>();
        for (Cell cell : EsciDrift.cells()) {
            results.put(cell, Stream.of(10, 5, 1, 10, 5).map(good -> result(List.of(1, 5, 10), good)).toList());
        }
        String summary = EsciDrift.summary(results);
        assertTrue(summary.contains("longest good epoch: median 5, worst 1, per seed [10, 5, 1, 10, 5]"), summary);
        assertTrue(summary.endsWith("Outcome by the rules of D16: DANGER, default epoch length none\n"), summary);
    }

    /** 100 queries, none differs up to {@code good}, and all differ after it. */
    private static Result result(List<Integer> checkpoints, int good) {
        List<Checkpoint> counts = checkpoints.stream().map(c -> new Checkpoint(c, c <= good ? 0 : 100, 0)).toList();
        return new Result(counts, Collections.nCopies(100, EpochDrift.NEVER));
    }

    @Test
    void aSummaryUsesOnlyCompleteRunsOfItsOwnVersion() {
        List<Integer> checkpoints = List.of(1, 5, 10);
        Result r = result(checkpoints, 5);
        List<String> lines = ("Real products. Version abc\n" + EsciDrift.toText(r)).lines().toList();
        assertEquals(r, EsciDrift.saved(lines, "abc", 100, checkpoints));
        assertThrows(IllegalStateException.class, () -> EsciDrift.saved(lines, "abc-dirty", 100, checkpoints));
        assertThrows(IllegalStateException.class, () -> EsciDrift.saved(lines, "bc", 100, checkpoints));
        assertThrows(IllegalStateException.class, () -> EsciDrift.saved(lines, "abc", 1_000, checkpoints));
        assertThrows(IllegalStateException.class, () -> EsciDrift.saved(lines, "abc", 100, List.of(1, 5, 20)));
    }

    /** The folder of the test is outside the repository. There git gives an error text, which is not a version. */
    @Test
    void withoutGitThereIsNoVersion() {
        assertThrows(IllegalStateException.class, () -> SmallCatalogueDrift.version(dir));
    }

    @Test
    void newTextsComeInTheRightOrder() throws IOException {
        EsciReplayTest.writeFiles(dir);
        EsciData data = EsciData.load(dir, new TextAnalysis());
        int[] aside = EsciChanges.rowsFrom(data, EsciReplayTest.PRODUCTS);
        assertEquals(EsciReplayTest.ASIDE, aside.length);
        int[] same = EsciChanges.shuffled(aside, new SplittableRandom(1));
        int[] collection = EsciChanges.newCollection(data, aside, new SplittableRandom(1));
        assertArrayEquals(same, EsciDrift.inOrder(NewTexts.SAME, data, aside, new SplittableRandom(1)));
        assertArrayEquals(collection, EsciDrift.inOrder(NewTexts.NEW_COLLECTION, data, aside, new SplittableRandom(1)));
        for (int[] rows : List.of(same, collection)) {
            assertArrayEquals(aside, Arrays.stream(rows).sorted().toArray(), "every product once");
        }
        double last = 2;
        for (int row : collection) {
            double similarity = 0;
            for (int d = 0; d < 8; d++) {
                similarity += (double) data.product(collection[0], 1, 1).vector()[d] * data.product(row, 1, 1).vector()[d];
            }
            assertTrue(similarity <= last + 1e-6, "nearest first");
            last = similarity;
        }
        assertTrue(last < 0, "the last one points the other way");
    }

    @Test
    void changesUseTheGivenSharesAndOrder() throws IOException {
        EsciReplayTest.writeFiles(dir);
        EsciData data = EsciData.load(dir, new TextAnalysis());
        EsciReplay.Start start = EsciReplay.start(data, new EsciReplay.Settings(EsciReplayTest.PRODUCTS, EsciReplayTest.PRODUCTS, 0, 0, 1, 1, 5));
        int[] rows = EsciChanges.shuffled(EsciChanges.rowsFrom(data, EsciReplayTest.PRODUCTS), new SplittableRandom(2));
        EsciChanges changes = new EsciChanges(data, start, rows, Mix.PRICE_HEAVY, new SplittableRandom(3));
        int[] count = new int[4]; // insert, delete, price, text
        int used = 0;
        for (int i = 0; i < 1_000; i++) {
            ShopChange c = changes.get();
            ShopProduct before = changes.before();
            if (c.after() == null) {
                count[1]++;
            } else if (before == null || !before.text().equals(c.after().text())) {
                ShopProduct expected = data.product(rows[used++], c.productId(), c.after().priceCents());
                assertEquals(expected.text(), c.after().text());
                assertEquals(expected.category(), c.after().category());
                assertArrayEquals(expected.vector(), c.after().vector());
                count[before == null ? 0 : 3]++;
                assertTrue(before == null || before.priceCents() == c.after().priceCents(), "a text change keeps the price");
            } else {
                count[2]++;
            }
        }
        int[] percent = {10, 10, 75, 5};
        for (int i = 0; i < 4; i++) {
            assertEquals(percent[i], count[i] / 10.0, 3.0, "kind " + i);
        }
    }

    @Test
    void aSavedRunIsReadBackAndTheSeedDecidesEverything() throws IOException {
        EsciReplayTest.writeFiles(dir);
        EsciData data = EsciData.load(dir, new TextAnalysis());
        Cell cell = new Cell(EsciReplayTest.PRODUCTS, Mix.BALANCED, NewTexts.NEW_COLLECTION);
        List<Integer> checkpoints = List.of(1, 10, 100, 300);
        Result r = EsciDrift.run(data, cell, 7, EsciReplayTest.PRODUCTS, 30, checkpoints, new ByteBuffersDirectory());
        assertEquals(30, r.firstDifference().size());
        assertTrue(r.checkpoints().getLast().differing() > 5, r.toString());
        assertEquals(r, EsciDrift.fromText(("a title\nchanges,x,y\n" + EsciDrift.toText(r)).lines().toList()));
        assertEquals(r, EsciDrift.run(data, cell, 7, EsciReplayTest.PRODUCTS, 30, checkpoints, new ByteBuffersDirectory()));
        Result other = EsciDrift.run(data, cell, 8, EsciReplayTest.PRODUCTS, 30, checkpoints, new ByteBuffersDirectory());
        assertTrue(!r.equals(other), "another seed gives another run");
        assertThrows(IllegalArgumentException.class, () -> EsciDrift.fromText(List.of("1,0,0")));
    }
}
