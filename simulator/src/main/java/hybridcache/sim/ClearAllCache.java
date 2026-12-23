package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Product;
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
    private final Map<String, SearchCause> gone = new HashMap<>();
    private final long[] causes = new long[SearchCause.values().length];
    private final boolean stopOnEviction;

    ClearAllCache(SimParams params, SearchBackend backend, long budgetBytes) {
        this(params, backend, budgetBytes, false);
    }

    /** With {@code stopOnEviction}, one instance stands for every budget; see TtlCache. */
    ClearAllCache(SimParams params, SearchBackend backend, long budgetBytes, boolean stopOnEviction) {
        this.params = params;
        this.backend = new CountingBackend(backend);
        this.lru = new LruBudget(budgetBytes);
        this.stopOnEviction = stopOnEviction;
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
        causes[gone.getOrDefault(query.key(), SearchCause.FIRST).ordinal()] += 2;
        List<Long> fresh = NoCache.searchAndFuse(params, backend, query);
        entries.put(query.key(), fresh);
        lru.setSize(query.key(), MemoryModel.clearAllEntry(fresh.size()));
        for (String key : lru.evictToFit(query.key())) {
            if (stopOnEviction) {
                throw new IllegalStateException(name() + " evicted " + key + ": it no longer stands for every budget");
            }
            entries.remove(key);
            gone.put(key, SearchCause.EVICTED);
        }
        return fresh;
    }

    @Override
    public void change(Change change, Product before) {
        for (String key : entries.keySet()) {
            gone.put(key, SearchCause.CLEARED);
        }
        entries.clear();
        lru.clear();
    }

    @Override
    public long[] searchesByCause() {
        return causes.clone();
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
