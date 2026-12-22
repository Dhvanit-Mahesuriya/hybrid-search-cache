package hybridcache.core;

import java.util.List;

/** The real search the cache avoids. Every call is one "list-search" in the cost counts. */
public interface SearchBackend {
    /** The best {@code limit} matches of one list, filter applied, in RANK_ORDER. */
    List<ScoredId> search(Query query, ListKind kind, int limit);

    /** Sequence number of the last change this backend has applied. */
    long seq();
}
