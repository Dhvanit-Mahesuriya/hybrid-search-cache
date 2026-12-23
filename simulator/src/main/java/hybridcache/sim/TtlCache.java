package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.SearchBackend;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Strategy 2: keep the top K for {@code ttl} requests of logical time, ignoring product changes.
 * An entry created at request t serves requests t .. t + ttl - 1. With ttl = 1 it never serves a hit.
 */
final class TtlCache implements Strategy {
    private record Entry(List<Long> topK, long createdAt) {
    }

    private final SimParams params;
    private final long ttl;
    private final CountingBackend backend;
    private final LruBudget lru;
    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<String, SearchCause> gone = new HashMap<>();
    private final long[] causes = new long[SearchCause.values().length];
    private final boolean stopOnEviction;

    TtlCache(SimParams params, long ttl, SearchBackend backend, long budgetBytes) {
        this(params, ttl, backend, budgetBytes, false);
    }

    /**
     * With {@code stopOnEviction}, one instance stands for every budget (review item 1a): its largest possible
     * size is below the smallest budget, so it never evicts. If it ever does, the run stops.
     */
    TtlCache(SimParams params, long ttl, SearchBackend backend, long budgetBytes, boolean stopOnEviction) {
        if (ttl < 1) {
            throw new IllegalArgumentException("ttl must be >= 1");
        }
        this.params = params;
        this.ttl = ttl;
        this.backend = new CountingBackend(backend);
        this.lru = new LruBudget(budgetBytes);
        this.stopOnEviction = stopOnEviction;
    }

    @Override
    public String name() {
        return "ttl-" + ttl;
    }

    @Override
    public List<Long> read(Query query, long now) {
        Entry e = entries.get(query.key());
        if (e != null && now - e.createdAt() < ttl) {
            lru.touch(query.key());
            return e.topK();
        }
        SearchCause cause = e != null ? SearchCause.EXPIRED : gone.getOrDefault(query.key(), SearchCause.FIRST);
        causes[cause.ordinal()] += 2;
        List<Long> fresh = NoCache.searchAndFuse(params, backend, query);
        entries.put(query.key(), new Entry(fresh, now));
        lru.setSize(query.key(), MemoryModel.ttlEntry(fresh.size()));
        lru.touch(query.key());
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
        // TTL ignores changes by design; results go stale until they expire.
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
