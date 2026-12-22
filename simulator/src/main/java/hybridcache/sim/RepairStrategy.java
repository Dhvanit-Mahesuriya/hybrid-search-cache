package hybridcache.sim;

import hybridcache.core.CacheConfig;
import hybridcache.core.CacheEntry;
import hybridcache.core.Change;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.RepairingCache;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Strategy 5: the M1 repairing cache (lazy refill), under the same LRU byte budget. */
final class RepairStrategy implements Strategy {
    private final SimParams params;
    private final CountingBackend backend;
    private final RepairingCache cache;
    private final LruBudget lru;
    private final Map<String, SearchCause> gone = new HashMap<>();
    private final long[] causes = new long[SearchCause.values().length];

    RepairStrategy(SimParams params, Scoring scoring, SearchBackend backend, long budgetBytes) {
        this.params = params;
        this.backend = new CountingBackend(backend);
        this.cache = new RepairingCache(
                new CacheConfig(params.topK(), params.depthL(), params.spareR(), params.rrfK(), RefillPolicy.LAZY),
                this.backend, scoring);
        this.lru = new LruBudget(budgetBytes);
    }

    @Override
    public String name() {
        return "repair";
    }

    @Override
    public List<Long> read(Query query, long now) {
        boolean stored = cache.entry(query).isPresent();
        long before = backend.listSearches();
        List<Long> result = cache.get(query);
        SearchCause cause = stored ? SearchCause.REFILL : gone.getOrDefault(query.key(), SearchCause.FIRST);
        causes[cause.ordinal()] += backend.listSearches() - before;
        CacheEntry entry = cache.entry(query).orElseThrow();
        lru.setSize(query.key(), MemoryModel.repairEntry(entry, result.size()));
        lru.touch(query.key());
        for (String key : lru.evictToFit(query.key())) {
            cache.remove(key);
            gone.put(key, SearchCause.EVICTED);
        }
        return result;
    }

    @Override
    public void change(Change change) {
        // Only entries whose lists changed can change size (review item 4b); the result size changes on reads.
        for (CacheEntry entry : cache.apply(change)) {
            lru.setSize(entry.query().key(), MemoryModel.repairEntry(entry, entry.topK().size()));
        }
        for (String key : lru.evictToFit(null)) {
            cache.remove(key);
            gone.put(key, SearchCause.EVICTED);
        }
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
        return cache.entries().size();
    }
}
