package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import java.util.List;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/** The golden example of the brief (L = 4, K = 2) with real BM25 and real vectors: N flips an order without being in it. */
class GoldenLuceneTest {
    static final long A = 1, B = 2, C = 3, D = 4, E = 5, F = 6, N = 7;
    static final TextAnalysis ANALYSIS = new TextAnalysis();
    static final Query MUG = new Query("mug", ANALYSIS.queryTerms("Mug"), degrees(0), Filter.ANY);

    @Test
    void newProductFlipsTheOrderWithoutEnteringTheResult() {
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), ANALYSIS)) {
            // Texts have five words each, so more mugs mean a better text rank. A smaller angle means a better vector rank.
            catalog.upsert(1, product(A, "mug mug mug mug mug", 40));
            catalog.upsert(2, product(B, "mug mug mug red cup", 20));
            catalog.upsert(3, product(C, "plain white tea cup set", 10));
            catalog.upsert(4, product(D, "big glass bowl with lid", 30));
            catalog.upsert(5, product(E, "mug mug small blue cup", 50));
            catalog.upsert(6, product(F, "mug one green metal cup", 60));
            catalog.startEpoch();

            assertEquals(List.of(A, B, E, F), ids(catalog, ListKind.TEXT));
            assertEquals(List.of(C, B, D, A), ids(catalog, ListKind.VECTOR));
            assertEquals(List.of(B, A), fused(catalog));

            catalog.upsert(7, product(N, "mug mug mug mug cup", 70));

            assertEquals(List.of(A, N, B, E), ids(catalog, ListKind.TEXT));
            assertEquals(List.of(C, B, D, A), ids(catalog, ListKind.VECTOR));
            assertEquals(List.of(A, B), fused(catalog));

            catalog.delete(8, N);
            assertEquals(List.of(B, A), fused(catalog));
            assertEquals(8, catalog.seq());
        }
    }

    private static List<Long> fused(LuceneCatalog catalog) {
        return Rrf.fuse(ids(catalog, ListKind.TEXT), ids(catalog, ListKind.VECTOR), 4, 2, 60);
    }

    private static List<Long> ids(LuceneCatalog catalog, ListKind kind) {
        return catalog.search(MUG, kind, 4).stream().map(ScoredId::productId).toList();
    }

    private static ShopProduct product(long id, String text, double degrees) {
        return new ShopProduct(id, text, degrees(degrees), 100, ShopProduct.NO_BRAND);
    }

    private static float[] degrees(double angle) {
        return new float[] {(float) Math.cos(Math.toRadians(angle)), (float) Math.sin(Math.toRadians(angle))};
    }
}
