package hybridcache.core;

import java.util.List;
import java.util.function.ToLongFunction;

/**
 * The cache chosen by D14: small entries only. A miss searches both lists and keeps the answer and one key per list. A
 * product change deletes every entry that it may affect; an entry is never edited.
 *
 * <p>For one thread. The caller applies each change to the backend first, then to the cache, before the next read.
 *
 * <p>Statistics epochs (D16): every entry keeps the number of the epoch it was searched in. An entry of another epoch
 * counts as a miss. The given scoring must always belong to the current epoch of the backend.
 *
 * <p>Costs, with E entries: a hit is O(log E), a miss is two backend searches, a change scores the old and the new
 * version once for each entry and list, O(E).
 *
 * <p>Deleting a cached result when a changed document's score passes a stored score is a known idea (Blanco et al.,
 * SIGIR 2010; Bai and Junqueira, SIGIR 2012). See docs/RELATED_WORK.md.
 */
public final class SmallEntryCache {
    /** OUTDATED: read again in a later statistics epoch, and replaced by a new search. */
    public enum Removal { CHANGED, EVICTED, OUTDATED }

    /** Hears about every entry that leaves the cache. */
    @FunctionalInterface
    public interface RemovalListener {
        void removed(String key, Removal why);
    }

    private final CacheConfig config;
    private final SearchBackend backend;
    private final long budgetBytes;
    private final RemovalListener listener;
    private final SmallEntries entries;
    private long lastAppliedSeq;
    private long reads;
    private long hits;
    private long emptiedAfterErrors;

    /** {@code config}: only K, L and the RRF constant are used. This cache has no spare entries and no refill. */
    public SmallEntryCache(CacheConfig config, SearchBackend backend, Scoring scoring, long budgetBytes,
                           ToLongFunction<SmallEntry> bytesOf, RemovalListener listener) {
        if (budgetBytes < 0) {
            throw new IllegalArgumentException("budgetBytes must be >= 0: " + budgetBytes);
        }
        this.config = config;
        this.backend = backend;
        this.budgetBytes = budgetBytes;
        this.listener = listener;
        this.entries = new SmallEntries(scoring, bytesOf);
        this.lastAppliedSeq = backend.seq(); // no entry can be older than this
    }

    /** The top K product IDs for the query. Searches only if the answer is not stored. */
    public List<Long> get(Query query) {
        long now = ++reads;
        long epoch = backend.epoch();
        List<Long> stored = entries.read(query.key(), now, epoch);
        if (stored != null) {
            hits++;
            return stored;
        }
        boolean outdated = entries.isOutdated(query.key(), epoch);
        // Depth L is enough: fewer than L results mean fewer than L matches, otherwise the last one is at place L.
        List<ScoredId> text = backend.search(query, ListKind.TEXT, config.depthL());
        List<ScoredId> vector = backend.search(query, ListKind.VECTOR, config.depthL());
        List<Long> topK = List.copyOf(Rrf.fuse(ids(text), ids(vector), config.depthL(), config.topK(), config.rrfK()));
        entries.add(SmallEntry.of(epoch, query, topK, text, vector, config.depthL()), now); // replaces an outdated one
        if (outdated) {
            listener.removed(query.key(), Removal.OUTDATED);
        }
        while (entries.totalBytes() > budgetBytes) {
            listener.removed(entries.evictOldest(), Removal.EVICTED);
        }
        return topK;
    }

    /**
     * Deletes every entry that the change may affect. {@code before} is the live version of the product just before the
     * change, or null if there was none. It must be exact: with a wrong old version, a wrong answer can stay in the cache.
     * A change that was applied before has no effect.
     *
     * <p>If scoring fails, nobody knows which entries the change affects. Then every entry is deleted, the change counts
     * as applied, and the exception reaches the caller. So the answers stay right even if the caller only logs it.
     */
    public void apply(Change change, Product before) {
        long id = switch (change) {
            case Change.Upsert u -> u.product().id();
            case Change.Delete d -> d.productId();
        };
        if (before != null && before.id() != id) {
            throw new IllegalArgumentException("change of product " + id + " with the old version of product " + before.id());
        }
        if (change.seq() <= lastAppliedSeq) {
            return;
        }
        lastAppliedSeq = change.seq();
        List<String> deleted;
        try {
            deleted = entries.deleteAffected(change, before, backend.epoch());
        } catch (RuntimeException | Error e) {
            emptiedAfterErrors++;
            while (entries.size() > 0) {
                listener.removed(entries.evictOldest(), Removal.CHANGED);
            }
            throw e;
        }
        deleted.forEach(key -> listener.removed(key, Removal.CHANGED));
    }

    /** How often a failed scoring emptied the cache. Not part of {@link CacheStats}, so the simulator's results stay as they are. */
    public long emptiedAfterErrors() {
        return emptiedAfterErrors;
    }

    public CacheStats stats() {
        long misses = reads - hits;
        return new CacheStats(hits, misses, 2 * misses, 0);
    }

    public long totalBytes() {
        return entries.totalBytes();
    }

    public int size() {
        return entries.size();
    }

    private static List<Long> ids(List<ScoredId> list) {
        return list.stream().map(ScoredId::productId).toList();
    }
}
