package hybridcache.core;

import java.util.Set;

/**
 * A normalized query. {@code key} identifies it in the cache. The vector is not copied; callers must not change it later,
 * because the cache scores changed products with it.
 */
public record Query(String key, Set<String> terms, float[] vector, Filter filter) {
    public Query {
        terms = Set.copyOf(terms);
    }
}
