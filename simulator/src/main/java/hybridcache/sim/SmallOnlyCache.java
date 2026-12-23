package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Small entries only (D14, test point 2): a miss searches both lists and stores a small entry at once.
 * It shows how much of the result of shrink comes from the small entries alone.
 */
final class SmallOnlyCache implements Strategy {
    private final SimParams params;
    private final CountingBackend backend;
    private final long budgetBytes;
    private final SmallEntries small;
    private final Map<String, SearchCause> gone = new HashMap<>();
    private final long[] causes = new long[SearchCause.values().length];

    SmallOnlyCache(SimParams params, Scoring scoring, SearchBackend backend, long budgetBytes, EntrySize entrySize) {
        this.params = params;
        this.backend = new CountingBackend(backend);
        this.budgetBytes = budgetBytes;
        this.small = new SmallEntries(scoring, entrySize);
    }

    @Override
    public String name() {
        return "small-only";
    }

    @Override
    public List<Long> read(Query query, long now) {
        List<Long> stored = small.read(query.key(), now);
        if (stored != null) {
            return stored;
        }
        // Depth L is enough: fewer than L results mean fewer than L matches, otherwise the last one is at place L.
        List<ScoredId> text = backend.search(query, ListKind.TEXT, params.depthL());
        List<ScoredId> vector = backend.search(query, ListKind.VECTOR, params.depthL());
        causes[gone.getOrDefault(query.key(), SearchCause.FIRST).ordinal()] += 2;
        List<Long> topK = Rrf.fuse(SimBackend.ids(text), SimBackend.ids(vector), params.depthL(), params.topK(),
                params.rrfK());
        small.add(SmallEntry.of(query, topK, text, vector, params.depthL()), now);
        while (small.totalBytes() > budgetBytes) {
            gone.put(small.evictOldest(), SearchCause.EVICTED);
        }
        return topK;
    }

    @Override
    public void change(Change change, Product before) {
        for (String key : small.deleteAffected(change, before)) {
            gone.put(key, SearchCause.INVALIDATED);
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
        return small.totalBytes();
    }

    @Override
    public int entries() {
        return small.size();
    }

    @Override
    public int smallEntries() {
        return small.size();
    }
}
