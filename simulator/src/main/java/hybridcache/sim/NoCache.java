package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.SearchBackend;

import java.util.List;

/** Strategy 1: search both lists on every request. */
final class NoCache implements Strategy {
    private final SimParams params;
    private final CountingBackend backend;

    NoCache(SimParams params, SearchBackend backend) {
        this.params = params;
        this.backend = new CountingBackend(backend);
    }

    static List<Long> searchAndFuse(SimParams params, CountingBackend backend, Query query) {
        return Rrf.fuse(SimBackend.ids(backend.search(query, ListKind.TEXT, params.depthL())),
                SimBackend.ids(backend.search(query, ListKind.VECTOR, params.depthL())),
                params.depthL(), params.topK(), params.rrfK());
    }

    @Override
    public String name() {
        return "no-cache";
    }

    @Override
    public List<Long> read(Query query, long now) {
        return searchAndFuse(params, backend, query);
    }

    @Override
    public void change(Change change) {
        // Nothing is stored, so nothing can go stale.
    }

    @Override
    public long listSearches() {
        return backend.listSearches();
    }

    @Override
    public long accountedBytes() {
        return 0;
    }

    @Override
    public int entries() {
        return 0;
    }
}
