package hybridcache.sim;

import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.core.SearchBackend;

import java.util.List;

/** One strategy's view of the shared backend. Every call is one list-search for that strategy. */
final class CountingBackend implements SearchBackend {
    private final SearchBackend delegate;
    private long listSearches = 0;

    CountingBackend(SearchBackend delegate) {
        this.delegate = delegate;
    }

    @Override
    public List<ScoredId> search(Query query, ListKind kind, int limit) {
        listSearches++;
        return delegate.search(query, kind, limit);
    }

    @Override
    public long seq() {
        return delegate.seq();
    }

    @Override
    public long epoch() {
        return delegate.epoch();
    }

    long listSearches() {
        return listSearches;
    }
}
