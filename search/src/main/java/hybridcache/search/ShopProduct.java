package hybridcache.search;

import hybridcache.core.Product;

/**
 * A product as the shop stores it: raw text, not yet split into words. The index and the cache both start from this
 * record, so an old and a new version of a product are treated in the same way.
 */
public record ShopProduct(long id, String text, float[] vector, long priceCents, int category) {
    /** Category of a product without a brand. No query filters on it (D16). */
    public static final int NO_BRAND = 0;

    public ShopProduct {
        double squares = 0;
        for (float x : vector) {
            squares += (double) x * x;
        }
        // Written so that NaN fails too.
        if (!(Math.abs(squares - 1) < 1e-3)) {
            throw new IllegalArgumentException("vector of product " + id + " must have length 1, squared length is " + squares);
        }
    }

    /** The form that the cache scores: words counted by the same analyzer as in the index. */
    public Product analyzed(TextAnalysis analysis) {
        return new Product(id, analysis.termCounts(text), vector, priceCents, category);
    }
}
