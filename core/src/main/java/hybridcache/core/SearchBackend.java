package hybridcache.core;

import java.util.List;

/** The real search the cache avoids. Every call is one "list-search" in the cost counts. */
public interface SearchBackend {
    /** The best {@code limit} matches of one list, filter applied, in RANK_ORDER. */
    List<ScoredId> search(Query query, ListKind kind, int limit);

    /** Sequence number of the last change this backend has applied. */
    long seq();

    /**
     * Number of the statistics epoch that the searches belong to (D16). Scores of different epochs cannot be compared.
     * A backend whose scores depend only on the product and the query always returns the same number.
     */
    long epoch();
}
