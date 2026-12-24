package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import java.util.List;
import java.util.Set;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.Version;
import org.junit.jupiter.api.Test;

class SmallCatalogueTest {
    private final TextAnalysis analysis = new TextAnalysis();

    @Test
    void textSearchFindsTheMugs() {
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
            long seq = 0;
            for (ShopProduct p : SmallCatalogue.load()) {
                catalog.upsert(++seq, p);
            }
            catalog.startEpoch();
            Query mug = new Query("enamel MUG", analysis.queryTerms("enamel MUG"), new float[] {1, 0, 0, 0}, Filter.ANY);
            List<Long> found = catalog.search(mug, ListKind.TEXT, 10).stream().map(ScoredId::productId).toList();
            assertEquals(Set.of(1L, 2L, 3L, 24L), Set.copyOf(found));
            assertEquals(24, found.getFirst(), "the only product with both words");
        }
    }

    @Test
    void productsWithoutBrandShareCategoryZero() {
        List<Long> noBrand = SmallCatalogue.load().stream()
                .filter(p -> p.category() == ShopProduct.NO_BRAND).map(ShopProduct::id).toList();
        assertEquals(List.of(6L, 13L, 22L), noBrand);
    }

    @Test
    void analyzerLowersCaseAndKeepsWordEndings() {
        assertEquals(Set.of("men's", "café", "usb", "c", "mugs"), analysis.queryTerms("Men's CAFÉ, USB-C mugs"));
    }

    @Test
    void vectorsMustHaveLengthOne() {
        assertThrows(IllegalArgumentException.class, () -> new ShopProduct(1, "x", new float[] {1, 1}, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ShopProduct(1, "x", new float[] {Float.NaN, 1}, 1, 0));
    }

    /** The methods that freeze the statistics are experimental. Read them again before changing this number (D16). */
    @Test
    void luceneVersionIsPinned() {
        assertEquals("10.6.1", Version.LATEST.toString());
    }
}
