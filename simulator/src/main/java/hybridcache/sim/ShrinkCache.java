package hybridcache.sim;

import hybridcache.core.ByLastRead;
import hybridcache.core.CacheConfig;
import hybridcache.core.CacheEntry;
import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.RepairingCache;
import hybridcache.core.Rrf;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;
import hybridcache.core.SmallEntries;
import hybridcache.core.SmallEntry;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Strategy "shrink" (D14). A miss stores a full entry: both lists, kept correct by the M1 repairing cache with its
 * spare entries (Yi et al., ICDE 2003). When memory is full, the full entry read longest ago becomes a small one,
 * which is only kept or deleted. Small entries are evicted only when no full entry is left.
 * Large and small cache entries are a known idea as well (Altingovde et al. 2011; Ozcan et al. 2013).
 */
final class ShrinkCache implements Strategy {
    private final SimParams params;
    private final CountingBackend backend;
    private final EntrySize entrySize;
    private final long budgetBytes;
    private final RepairingCache repairing; // holds the lists of the full entries
    private final ByLastRead<CacheEntry> full = new ByLastRead<>(); // the same entries, with size and last read
    private final SmallEntries small;
    private final Map<String, SearchCause> gone = new HashMap<>();
    private final long[] causes = new long[SearchCause.values().length];

    ShrinkCache(SimParams params, Scoring scoring, SearchBackend backend, long budgetBytes, EntrySize entrySize) {
        this.params = params;
        this.backend = new CountingBackend(backend);
        this.entrySize = entrySize;
        this.budgetBytes = budgetBytes;
        this.repairing = new RepairingCache(
                new CacheConfig(params.topK(), params.depthL(), params.spareR(), params.rrfK(), RefillPolicy.LAZY),
                this.backend, scoring);
        this.small = new SmallEntries(scoring, entrySize::ofSmall);
    }

    @Override
    public String name() {
        return "shrink";
    }

    @Override
    public List<Long> read(Query query, long now) {
        String key = query.key();
        List<Long> stored = small.read(key, now, backend.epoch());
        if (stored != null) {
            return stored; // rule 6: no search, and the entry stays small
        }
        boolean isFull = full.get(key) != null;
        long before = backend.listSearches();
        List<Long> result = repairing.get(query); // rule 1: a miss searches both lists; a hit refills short ones
        SearchCause cause = isFull ? SearchCause.REFILL : gone.getOrDefault(key, SearchCause.FIRST);
        causes[cause.ordinal()] += backend.listSearches() - before;
        CacheEntry entry = repairing.entry(query).orElseThrow();
        full.put(key, entry, now, MemoryModel.repairEntry(entrySize, entry, result.size()));
        makeRoom();
        return result;
    }

    @Override
    public void change(Change change, Product before) {
        for (String key : small.deleteAffected(change, before, backend.epoch())) {
            gone.put(key, SearchCause.INVALIDATED); // rule 5
        }
        for (CacheEntry entry : repairing.apply(change)) {
            full.resize(entry.query().key(), MemoryModel.repairEntry(entrySize, entry, entry.topK().size()));
        }
        makeRoom(); // only after every entry has seen the change
    }

    /** Rules 2 to 4. */
    private void makeRoom() {
        while (accountedBytes() > budgetBytes) {
            if (full.size() == 0) {
                gone.put(small.evictOldest(), SearchCause.EVICTED); // rule 4
                continue;
            }
            String key = full.oldest();
            CacheEntry entry = full.get(key);
            long lastRead = full.lastRead(key);
            full.remove(key);
            repairing.remove(key);
            if (needsRefill(entry)) {
                gone.put(key, SearchCause.EVICTED); // rule 3
            } else {
                small.add(shrink(entry), lastRead); // rule 2; shrinking is not a read
            }
        }
    }

    private boolean needsRefill(CacheEntry entry) {
        return entry.list(ListKind.TEXT).needsRefill(params.depthL())
                || entry.list(ListKind.VECTOR).needsRefill(params.depthL());
    }

    private SmallEntry shrink(CacheEntry entry) {
        List<Long> topK = entry.topK();
        if (!entry.fusedIsCurrent()) { // a list changed since the last read
            topK = Rrf.fuse(entry.list(ListKind.TEXT).ids(), entry.list(ListKind.VECTOR).ids(),
                    params.depthL(), params.topK(), params.rrfK());
        }
        return SmallEntry.of(backend.epoch(), entry.query(), topK, entry.list(ListKind.TEXT).entries(),
                entry.list(ListKind.VECTOR).entries(), params.depthL());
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
        return full.totalBytes() + small.totalBytes();
    }

    @Override
    public int entries() {
        return full.size() + small.size();
    }

    @Override
    public int smallEntries() {
        return small.size();
    }
}
