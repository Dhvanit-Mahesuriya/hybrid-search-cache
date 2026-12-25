package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hybridcache.core.CacheConfig;
import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.SmallEntryCache;
import java.util.List;
import java.util.Set;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/** Input that the review at the end of M3 used to get wrong answers. It must be refused before it reaches the cache. */
class InputChecksTest {
    private final TextAnalysis analysis = new TextAnalysis();

    private static ShopProduct product(long id, int category, float... vector) {
        return new ShopProduct(id, "red shoe", vector, 100, category);
    }

    private static Query query(String key, int category, float... vector) {
        return new Query(key, Set.of("red"), vector, new Filter(category, 0, 1000));
    }

    private LuceneCatalog catalog() {
        LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis);
        catalog.upsert(1, product(1, 1, 1, 0));
        catalog.upsert(2, product(2, 1, 0, 1));
        catalog.startEpoch();
        return catalog;
    }

    /** Category 9 has no product, so without a check the search finds nothing and nobody notices the bad vector. */
    @Test
    void aBadQueryVectorIsRefusedAndDoesNotHarmOtherEntries() {
        try (LuceneCatalog catalog = catalog()) {
            SmallEntryCache cache = new SmallEntryCache(new CacheConfig(10, 100, 0, 60, RefillPolicy.LAZY), catalog,
                    catalog.scoring(), 100, e -> 1, (key, why) -> { });
            Query good = query("good", Filter.ANY_CATEGORY, 1, 0);
            assertEquals(List.of(1L, 2L), cache.get(good));
            for (float[] bad : List.of(new float[] {1, 0, 0}, new float[] {Float.NaN, 0}, new float[] {3e38f, 3e38f}, new float[0])) {
                assertThrows(IllegalArgumentException.class, () -> cache.get(query("bad", 9, bad)));
            }
            ShopProduct third = product(3, 9, 1, 0);
            catalog.upsert(3, third);
            cache.apply(new Change.Upsert(3, third.analyzed(analysis)), null);
            assertEquals(List.of(1L, 2L, 3L), cache.get(good)); // 2 and 3 have the same RRF score
        }
    }

    @Test
    void everyProductHasAVectorOfTheSameLength() {
        try (LuceneCatalog catalog = catalog()) {
            assertThrows(IllegalArgumentException.class, () -> catalog.upsert(3, product(2, 1, 0, 0, 1)));
            assertEquals(2, catalog.search(query("q", 1, 1, 0), ListKind.VECTOR, 10).size());
            assertEquals(2, catalog.seq(), "a refused change does not count");
        }
    }

    @Test
    void changeNumbersStartAtOne() {
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
            assertThrows(IllegalArgumentException.class, () -> catalog.upsert(0, product(1, 1, 1, 0)));
            assertThrows(IllegalArgumentException.class, () -> catalog.delete(-1, 1));
        }
    }

    @Test
    void aSearchNeedsAPositiveLimit() {
        try (LuceneCatalog catalog = catalog()) {
            for (ListKind kind : ListKind.values()) {
                assertThrows(IllegalArgumentException.class, () -> catalog.search(query("q", 1, 1, 0), kind, 0));
            }
        }
    }
}
