package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Query;
import hybridcache.core.SearchBackend;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Strategy 3: keep the top K; drop every entry on any product change. */
final class ClearAllCache implements Strategy {
    private final SimParams params;
    private final CountingBackend backend;
    private final LruBudget lru;
    private final Map<String, List<Long>> entries = new HashMap<>();

    ClearAllCache(SimParams params, SearchBackend backend, long budgetBytes) {
        this.params = params;
        this.backend = new CountingBackend(backend);
        this.lru = new LruBudget(budgetBytes);
    }

    @Override
    public String name() {
        return "clear-all";
    }

    @Override
    public List<Long> read(Query query, long now) {
        List<Long> cached = entries.get(query.key());
        if (cached != null) {
            lru.touch(query.key());
            return cached;
        }
        List<Long> fresh = NoCache.searchAndFuse(params, backend, query);
        entries.put(query.key(), fresh);
        lru.setSize(query.key(), MemoryModel.clearAllEntry(fresh.size()));
        lru.evictToFit(query.key()).forEach(entries::remove);
        return fresh;
    }

    @Override
    public void change(Change change) {
        entries.clear();
        lru.clear();
    }

    @Override
    public long listSearches() {
        return backend.listSearches();
    }

    @Override
    public long accountedBytes() {
        return lru.totalBytes();
    }

    @Override
    public int entries() {
        return entries.size();
    }
}
