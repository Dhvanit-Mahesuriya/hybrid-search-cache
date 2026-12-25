package hybridcache.sim;

import hybridcache.core.CacheConfig;
import hybridcache.core.Change;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;
import hybridcache.core.SmallEntryCache;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Small entries only (D14, test point 2), as a strategy of the simulator. The cache itself is in core. This class only
 * counts its searches and why they were needed.
 */
final class SmallOnlyCache implements Strategy {
    private final CountingBackend backend;
    private final SmallEntryCache cache;
    private final Map<String, SearchCause> gone = new HashMap<>();
    private final long[] causes = new long[SearchCause.values().length];

    SmallOnlyCache(SimParams params, Scoring scoring, SearchBackend backend, long budgetBytes, EntrySize entrySize) {
        this.backend = new CountingBackend(backend);
        this.cache = new SmallEntryCache(
                new CacheConfig(params.topK(), params.depthL(), params.spareR(), params.rrfK(), RefillPolicy.LAZY),
                this.backend, scoring, budgetBytes, entrySize::ofSmall, (key, why) -> gone.put(key, switch (why) {
                    case CHANGED -> SearchCause.INVALIDATED;
                    case EVICTED -> SearchCause.EVICTED;
                    case OUTDATED -> throw new IllegalStateException("a run has only one statistics epoch");
                }));
    }

    @Override
    public String name() {
        return "small-only";
    }

    @Override
    public List<Long> read(Query query, long now) {
        // Before the read: a new entry that does not fit is evicted at once, which must not count for this read.
        SearchCause cause = gone.getOrDefault(query.key(), SearchCause.FIRST);
        long before = backend.listSearches();
        List<Long> topK = cache.get(query);
        causes[cause.ordinal()] += backend.listSearches() - before;
        return topK;
    }

    @Override
    public void change(Change change, Product before) {
        cache.apply(change, before);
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
        return cache.totalBytes();
    }

    @Override
    public int entries() {
        return cache.size();
    }

    @Override
    public int smallEntries() {
        return cache.size();
    }
}
