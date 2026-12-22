package hybridcache.core;

import java.util.OptionalDouble;

/**
 * Scores one product for one query and one list. Empty means "does not match".
 * The repair rules assume a score depends only on the query and the product (fixed within an epoch).
 */
public interface Scoring {
    OptionalDouble score(ListKind kind, Query query, Product product);
}
