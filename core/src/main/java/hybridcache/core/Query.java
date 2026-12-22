package hybridcache.core;

import java.util.Set;

/** A normalized query. {@code key} identifies it in the cache. */
public record Query(String key, Set<String> terms, float[] vector, Filter filter) {
    public Query {
        terms = Set.copyOf(terms);
    }
}
