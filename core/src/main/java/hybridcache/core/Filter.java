package hybridcache.core;

/** Cheap structured filter: an optional category and an inclusive price range. */
public record Filter(int category, long minPriceCents, long maxPriceCents) {
    public static final int ANY_CATEGORY = -1;
    public static final Filter ANY = new Filter(ANY_CATEGORY, Long.MIN_VALUE, Long.MAX_VALUE);

    public Filter {
        if (category < ANY_CATEGORY) {
            throw new IllegalArgumentException("category must be >= 0, or ANY_CATEGORY (-1): " + category);
        }
    }

    public boolean passes(Product p) {
        boolean categoryOk = category == ANY_CATEGORY || category == p.category();
        return categoryOk && p.priceCents() >= minPriceCents && p.priceCents() <= maxPriceCents();
    }
}
