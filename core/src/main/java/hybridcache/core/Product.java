package hybridcache.core;

import java.util.Set;

/** A catalogue item. The vector is not copied; callers must not change it after creating the product. */
public record Product(long id, Set<String> terms, float[] vector, long priceCents, int category) {
    public Product {
        terms = Set.copyOf(terms);
    }
}
