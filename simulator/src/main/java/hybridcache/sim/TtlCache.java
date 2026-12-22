package hybridcache.sim;

import hybridcache.core.Change;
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

    TtlCache(SimParams params, long ttl, SearchBackend backend, long budgetBytes) {
        if (ttl < 1) {
            throw new IllegalArgumentException("ttl must be >= 1");
        }
        this.params = params;
        this.ttl = ttl;
        this.backend = new CountingBackend(backend);
        this.lru = new LruBudget(budgetBytes);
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
        List<Long> fresh = NoCache.searchAndFuse(params, backend, query);
        entries.put(query.key(), new Entry(fresh, now));
        lru.setSize(query.key(), MemoryModel.ttlEntry(fresh.size()));
        lru.touch(query.key());
        lru.evictToFit(query.key()).forEach(entries::remove);
        return fresh;
    }

    @Override
    public void change(Change change) {
        // TTL ignores changes by design; results go stale until they expire.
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
