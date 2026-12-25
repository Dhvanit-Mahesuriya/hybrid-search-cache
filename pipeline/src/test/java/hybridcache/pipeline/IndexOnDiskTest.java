package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.ShopProduct;
import hybridcache.search.TextAnalysis;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The index of the pipeline on disk: its commit holds the products and the number of the last change together (D17). */
class IndexOnDiskTest {
    private final TextAnalysis analysis = new TextAnalysis();
    @TempDir
    Path folder;

    private LuceneCatalog open(Directory directory) {
        return LuceneCatalog.openForPipeline(directory, analysis, Long.MAX_VALUE);
    }

    private static Query anyQuery() {
        return new Query("any", Set.of("red", "blue", "green", "shoe", "boot", "mug"), new float[] {1, 0, 0, 0}, Filter.ANY);
    }

    @Test
    void aCrashLosesWhatIsNotCommittedAndNothingElse() throws IOException {
        SplittableRandom random = new SplittableRandom(1);
        Map<Long, Long> committed = new HashMap<>();
        try (Directory directory = FSDirectory.open(folder)) {
            assertFalse(LuceneCatalog.hasCommit(directory));
            LuceneCatalog catalog = open(directory);
            assertEquals(0, catalog.seq());
            for (long seq = 1; seq <= 5; seq++) {
                catalog.upsert(seq, Products.random(seq, random));
                committed.put(seq, seq);
            }
            catalog.delete(6, 2);
            committed.remove(2L);
            catalog.commit();
            catalog.upsert(7, Products.random(9, random)); // lost in the crash
            catalog.closeWithoutCommit();

            assertTrue(LuceneCatalog.hasCommit(directory));
            LuceneCatalog reopened = open(directory);
            assertEquals(6, reopened.seq());
            assertEquals(committed, reopened.lastSeqs());
            reopened.startEpoch();
            assertEquals(4, reopened.search(anyQuery(), ListKind.VECTOR, 10).size());
            reopened.upsert(6, Products.random(10, random)); // already in the commit: no effect
            reopened.upsert(7, Products.random(9, random));
            reopened.refresh();
            committed.put(9L, 7L);
            assertEquals(committed, reopened.lastSeqs());
            assertThrows(IllegalArgumentException.class, () -> reopened.upsert(8, new ShopProduct(11, "red", new float[] {1, 0}, 1, 1)),
                    "the vector length comes back from the commit");
            reopened.close(); // no commit on close in the pipeline: its number could be too old
            assertEquals(6, open(directory).seq());
        }
    }

    @Test
    void searchesSeeAChangeOnlyAfterARefresh() throws IOException {
        SplittableRandom random = new SplittableRandom(2);
        try (Directory directory = FSDirectory.open(folder); LuceneCatalog catalog = open(directory)) {
            catalog.upsert(1, Products.random(1, random));
            catalog.startEpoch();
            catalog.upsert(2, Products.random(2, random));
            assertEquals(1, catalog.search(anyQuery(), ListKind.VECTOR, 10).size());
            catalog.refresh();
            assertEquals(2, catalog.search(anyQuery(), ListKind.VECTOR, 10).size());
        }
    }

    @Test
    void aRebuildGivesTheSameIndexAsTheChanges() throws IOException {
        SplittableRandom random = new SplittableRandom(3);
        List<ShopProduct> products = new ArrayList<>();
        List<Long> lastSeqs = new ArrayList<>();
        Map<Long, Long> expected = new HashMap<>();
        for (long id = 1; id <= 50; id++) {
            products.add(Products.random(id, random));
            lastSeqs.add(100 + id);
            expected.put(id, 100 + id);
        }
        try (Directory directory = FSDirectory.open(folder)) {
            LuceneCatalog catalog = open(directory);
            catalog.upsert(1, Products.random(77, random)); // replaced by the rebuild
            catalog.rebuild(products, lastSeqs, 200);
            assertEquals(200, catalog.seq());
            assertEquals(expected, catalog.lastSeqs());
            catalog.commit();
            catalog.close();
            catalog = open(directory);
            assertEquals(200, catalog.seq());
            assertEquals(expected, catalog.lastSeqs());
            LuceneCatalog again = catalog;
            assertThrows(IllegalArgumentException.class, () -> again.rebuild(products, lastSeqs, 120), "a product newer than the number");
            catalog.close();
        }
    }
}
