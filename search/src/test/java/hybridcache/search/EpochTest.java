package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.CacheConfig;
import hybridcache.core.CacheStats;
import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.core.SmallEntryCache;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/** Statistics epochs (D16) on cases small enough to follow. Many epochs with random changes: CacheOnLuceneTest. */
class EpochTest {
    static final float[] EAST = {1, 0};
    static final float[] NORTH = {0, 1};
    static final float[] WEST = {-1, 0};

    private final TextAnalysis analysis = new TextAnalysis();
    private final List<String> removed = new ArrayList<>();

    /**
     * The new statistics turn the answer around, although no change touched the entry. At first "red" is rare, so the red
     * product wins the text list. Then many products with "red" arrive, all too long to reach the first two places. With
     * new statistics "mug" is the rare word: both mugs pass the red product, and product 2 wins.
     */
    @Test
    void anEntryOfAnOlderEpochIsNeverUsed() {
        try (LuceneCatalog catalog = catalog()) {
            long seq = 0;
            catalog.upsert(++seq, product(1, "red", NORTH));
            catalog.upsert(++seq, product(2, "mug", EAST));
            catalog.upsert(++seq, product(3, "mug one two three four five six seven eight nine", WEST));
            catalog.startEpoch();
            SmallEntryCache cache = cache(catalog, 2, 2);
            Query query = query("red mug", EAST);
            assertEquals(List.of(1L, 2L), ids(catalog.search(query, ListKind.TEXT, 2)));
            assertEquals(List.of(1L, 2L), cache.get(query), "both have places 1 and 2, the lower ID wins");

            for (long id = 10; id < 30; id++) {
                ShopProduct p = product(id, "red one two three four five six seven eight nine", WEST);
                catalog.upsert(++seq, p);
                cache.apply(new Change.Upsert(seq, p.analyzed(analysis)), null);
            }
            assertEquals(List.of(1L, 2L), cache.get(query));
            assertEquals(new CacheStats(1, 1, 2, 0), cache.stats(), "no change touched the entry");

            catalog.startEpoch();
            assertEquals(List.of(2L, 3L), ids(catalog.search(query, ListKind.TEXT, 2)), "even the long mug beats red now");
            assertEquals(List.of(2L, 1L), cache.get(query), "the stored answer is wrong now");
            assertEquals(List.of("red mug OUTDATED"), removed);
            assertEquals(new CacheStats(1, 2, 4, 0), cache.stats(), "an old entry counts as a miss");

            assertEquals(List.of(2L, 1L), cache.get(query));
            assertEquals(new CacheStats(2, 2, 4, 0), cache.stats(), "the new entry is used again");
        }
    }

    @Test
    void aWordThatIsNewInThisEpochWorksInSearchAndCache() throws IOException {
        try (LuceneCatalog catalog = catalog()) {
            long seq = 0;
            for (long id = 1; id <= 20; id++) {
                catalog.upsert(++seq, product(id, "mug number", WEST));
            }
            catalog.startEpoch();
            SmallEntryCache cache = cache(catalog, 2, 5);
            Query query = query("zorb", EAST);
            assertEquals(List.of(), catalog.search(query, ListKind.TEXT, 5));
            assertEquals(List.of(1L, 2L), cache.get(query), "no text match, so only the vector list counts");

            ShopProduct once = product(30, "zorb mug", WEST);
            ShopProduct twice = product(31, "zorb zorb", EAST);
            for (ShopProduct p : List.of(once, twice)) {
                catalog.upsert(++seq, p);
                cache.apply(new Change.Upsert(seq, p.analyzed(analysis)), null);
                assertEquals(fresh(catalog, query, 2, 5), cache.get(query));
            }
            List<ScoredId> found = catalog.search(query, ListKind.TEXT, 5);
            assertEquals(List.of(31L, 30L), ids(found));
            assertEquals(31L, cache.get(query).getFirst(), "first in both lists");
            assertEquals(found.get(1).score(), score(catalog, query, once), "search and cache give the same score");

            // Now the word is counted: in 2 of 22 products, no longer as if in 1 of 20.
            catalog.startEpoch();
            List<ScoredId> counted = catalog.search(query, ListKind.TEXT, 5);
            assertEquals(List.of(31L, 30L), ids(counted));
            assertNotEquals(found, counted);
            assertEquals(counted, plainLucene(catalog, query, 5), "the count is the one Lucene itself has");
            assertEquals(counted.get(1).score(), score(catalog, query, once));
            assertEquals(fresh(catalog, query, 2, 5), cache.get(query));
        }
    }

    /** Products 1 to 60 never change. In one epoch their scores must not move by a single bit, whatever else happens. */
    @Test
    void statisticsStayFrozenDuringChangesAndMerges() throws IOException {
        Random random = new Random(7);
        try (LuceneCatalog catalog = catalog()) {
            long seq = 0;
            List<ShopProduct> fixed = new ArrayList<>();
            for (long id = 1; id <= 60; id++) {
                fixed.add(product(id, text(random), EAST));
                catalog.upsert(++seq, fixed.getLast());
            }
            for (long id = 100; id < 400; id++) {
                catalog.upsert(++seq, product(id, text(random), WEST));
            }
            catalog.startEpoch();
            long epoch = catalog.epoch();
            List<Query> queries = List.of(query("w1", EAST), query("w2 w3", EAST), query("w1 w5 w9 w12", EAST));
            Map<String, Double> atStart = scoresOf(catalog, queries, fixed);
            assertTrue(atStart.size() > 60, "too few matches to mean anything");

            for (int change = 1; change <= 300; change++) {
                long id = 100 + random.nextInt(400);
                if (random.nextInt(3) == 0) {
                    catalog.delete(++seq, id);
                } else {
                    catalog.upsert(++seq, product(id, text(random) + "w1 w1 brandnew", WEST));
                }
                if (change % 10 == 0) {
                    assertEquals(atStart, scoresOf(catalog, queries, fixed), "after change " + change);
                }
            }
            assertTrue(catalog.currentReader().leaves().size() > 1 && catalog.currentReader().numDeletedDocs() > 0,
                    "a merge would have nothing to do");
            catalog.writer.forceMerge(1);
            assertEquals(atStart, scoresOf(catalog, queries, fixed), "after a merge");
            assertEquals(1, catalog.currentReader().leaves().size());
            assertEquals(0, catalog.currentReader().numDeletedDocs());
            assertEquals(epoch, catalog.epoch());

            catalog.startEpoch();
            assertEquals(epoch + 1, catalog.epoch());
            Map<String, Double> inNextEpoch = scoresOf(catalog, queries, fixed);
            assertEquals(atStart.keySet(), inNextEpoch.keySet());
            atStart.forEach((what, score) -> assertNotEquals(score, inNextEpoch.get(what), "the changes were big enough to see"));
        }
    }

    /** Deleted copies wait in the index until a merge. The statistics of a new epoch must not depend on that. */
    @Test
    void aMergeBeforeANewEpochChangesNothing() throws IOException {
        Random random = new Random(8);
        try (LuceneCatalog catalog = catalog()) {
            long seq = 0;
            for (long id = 1; id <= 300; id++) {
                catalog.upsert(++seq, product(id, text(random), EAST));
            }
            catalog.currentReader(); // writes the segment, so the deletions below leave dead copies in it
            for (long id = 5; id <= 300; id += 10) {
                catalog.delete(++seq, id);
            }
            assertEquals(30, catalog.currentReader().numDeletedDocs());
            Query query = query("w1 w2 w7", EAST);
            catalog.startEpoch();
            List<ScoredId> withDeadCopies = catalog.search(query, ListKind.TEXT, 100);
            catalog.writer.forceMerge(1);
            catalog.startEpoch();
            assertEquals(0, catalog.currentReader().numDeletedDocs());
            assertEquals(withDeadCopies, catalog.search(query, ListKind.TEXT, 100));
        }
    }

    /** With an epoch length of 3, changes 3, 6, 9 ... after the first epoch started begin a new one. */
    @Test
    void anEpochEndsAfterItsNumberOfChanges() {
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, 3)) {
            for (long seq = 1; seq <= 5; seq++) {
                catalog.upsert(seq, product(seq, "mug", EAST));
            }
            assertEquals(0, catalog.epoch(), "filling the catalogue starts no epoch");
            catalog.startEpoch();
            List<Long> epochs = new ArrayList<>();
            for (long seq = 6; seq <= 12; seq++) {
                catalog.upsert(seq, product(seq, "mug", EAST));
                catalog.upsert(seq, product(seq, "mug", EAST)); // delivered twice, counts once
                epochs.add(catalog.epoch());
            }
            assertEquals(List.of(1L, 1L, 2L, 2L, 2L, 3L, 3L), epochs);
            Query query = query("mug", EAST);
            catalog.delete(13, 1);
            catalog.delete(14, 2); // the last change belongs to the counted products of the new epoch
            assertEquals(4, catalog.epoch());
            assertEquals(plainLucene(catalog, query, 20), catalog.search(query, ListKind.TEXT, 20));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private Map<String, Double> scoresOf(LuceneCatalog catalog, List<Query> queries, List<ShopProduct> products) {
        Map<String, Double> scores = new HashMap<>();
        for (Query query : queries) {
            Map<Long, Double> found = new HashMap<>();
            catalog.search(query, ListKind.TEXT, 10_000).forEach(hit -> found.put(hit.productId(), hit.score()));
            for (ShopProduct p : products) {
                if (found.containsKey(p.id())) {
                    assertEquals(found.get(p.id()), score(catalog, query, p), "search and cache");
                    scores.put(query.key() + ", product " + p.id(), found.get(p.id()));
                }
            }
        }
        return scores;
    }

    private double score(LuceneCatalog catalog, Query query, ShopProduct p) {
        return catalog.scoring().score(ListKind.TEXT, query, p.analyzed(analysis)).getAsDouble();
    }

    /** Lucene with its own statistics. They are exact only without deleted copies, so the index is merged first. */
    private static List<ScoredId> plainLucene(LuceneCatalog catalog, Query query, int limit) throws IOException {
        catalog.writer.forceMerge(1);
        DirectoryReader reader = catalog.currentReader();
        IndexSearcher searcher = new IndexSearcher(reader);
        searcher.setSimilarity(LuceneCatalog.BM25);
        List<ScoredId> result = new ArrayList<>();
        var ids = reader.leaves().getFirst().reader().getNumericDocValues("id");
        Map<Integer, Double> hits = new java.util.TreeMap<>();
        for (var hit : searcher.search(LuceneCatalog.textQuery(query), 10_000).scoreDocs) {
            hits.put(hit.doc, (double) hit.score);
        }
        for (var hit : hits.entrySet()) {
            assertTrue(ids.advanceExact(hit.getKey()));
            result.add(new ScoredId(ids.longValue(), hit.getValue()));
        }
        result.sort(ScoredId.RANK_ORDER);
        return result.subList(0, Math.min(limit, result.size()));
    }

    private static List<Long> fresh(LuceneCatalog catalog, Query query, int topK, int depthL) {
        return Rrf.fuse(ids(catalog.search(query, ListKind.TEXT, depthL)), ids(catalog.search(query, ListKind.VECTOR, depthL)),
                depthL, topK, 60);
    }

    private SmallEntryCache cache(LuceneCatalog catalog, int topK, int depthL) {
        return new SmallEntryCache(new CacheConfig(topK, depthL, 0, 60, RefillPolicy.LAZY), catalog, catalog.scoring(), 1_000,
                entry -> 1, (key, why) -> removed.add(key + " " + why));
    }

    private LuceneCatalog catalog() {
        return new LuceneCatalog(new ByteBuffersDirectory(), analysis);
    }

    private Query query(String text, float[] vector) {
        return new Query(text, analysis.queryTerms(text), vector, Filter.ANY);
    }

    private static ShopProduct product(long id, String text, float[] vector) {
        return new ShopProduct(id, text, vector, 100, ShopProduct.NO_BRAND);
    }

    private static String text(Random random) {
        StringBuilder text = new StringBuilder();
        for (int i = 2 + random.nextInt(8); i > 0; i--) {
            text.append("w").append(1 + random.nextInt(15)).append(' ');
        }
        return text.toString();
    }

    private static List<Long> ids(List<ScoredId> list) {
        return list.stream().map(ScoredId::productId).toList();
    }
}
