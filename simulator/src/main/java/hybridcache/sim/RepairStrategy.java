package hybridcache.sim;

import hybridcache.core.CacheConfig;
import hybridcache.core.CacheEntry;
import hybridcache.core.Change;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.RepairingCache;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;

import java.util.List;

/** Strategy 5: the M1 repairing cache (lazy refill), under the same LRU byte budget. */
final class RepairStrategy implements Strategy {
    private final SimParams params;
    private final CountingBackend backend;
    private final RepairingCache cache;
    private final LruBudget lru;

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
        List<Long> result = cache.get(query);
        CacheEntry entry = cache.entry(query).orElseThrow();
        lru.setSize(query.key(), MemoryModel.repairEntry(entry, result.size()));
        lru.touch(query.key());
        lru.evictToFit(query.key()).forEach(cache::remove);
        return result;
    }

    @Override
    public void change(Change change) {
        cache.apply(change);
        for (CacheEntry entry : cache.entries()) {
            lru.setSize(entry.query().key(), MemoryModel.repairEntry(entry, entry.topK().size()));
        }
        lru.evictToFit(null).forEach(cache::remove);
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
