package hybridcache.pipeline;

import hybridcache.core.CacheConfig;
import hybridcache.core.CacheStats;
import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;
import hybridcache.core.SmallEntryCache;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.ShopProduct;
import hybridcache.search.TextAnalysis;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.NRTCachingDirectory;

/**
 * The index, the cache and the relay that brings every product change to both, in order (D17). It is the only way to
 * search: every search goes through the cache.
 *
 * <p><b>One read-write lock.</b> A search holds the read lock from the cache lookup until a missed answer is stored. A
 * change holds the write lock while it reaches the index and the cache. So no change can come between the searches of a
 * miss and storing its answer. Otherwise the cache could keep the answer of the catalogue before the change, and the change
 * would not delete it, because the entry did not exist yet (brief, trap 3; D8). The price: changes wait for running
 * searches, and searches wait while a change is applied.
 *
 * <p>The cache itself is for one thread, so lookups and misses also take a small lock of their own. In M4, one cache read
 * runs at a time; the read lock lets the fresh searches of the checks run beside it.
 *
 * <p>The cache is never saved. After a restart it starts empty, in a new statistics epoch.
 */
public final class Pipeline implements AutoCloseable {
    /**
     * @param cachedEntries   room in the cache, counted in entries
     * @param changesPerEpoch a new statistics epoch starts after this many changes (D16: 10,000 for 100,000 products)
     * @param batch           outbox rows read at a time; the index is committed after each batch
     */
    public record Settings(int topK, int depthL, int rrfConstant, long cachedEntries, long changesPerEpoch, int batch) {
        public Settings {
            if (batch < 1 || changesPerEpoch < 1) { // a batch of 0 would read nothing, and the start would never catch up
                throw new IllegalArgumentException("batch and changesPerEpoch must be >= 1: " + batch + ", " + changesPerEpoch);
            }
        }

        public static Settings defaults() {
            return new Settings(10, 100, 60, 10_000, 10_000, 100);
        }
    }

    /** What the pipeline has done since it started. */
    public record Stats(long appliedSeq, long databaseSeq, long applied, long duplicatesIgnored, long gapsWaited,
                        long scoringFailures, long cacheEmptied, long epoch, long rebuilds, long maxMicrosFromCommitToApplied,
                        long relayRetries) {
        /** Changes in the database that the index and the cache do not have yet. */
        public long lag() {
            return databaseSeq - appliedSeq;
        }
    }

    /** A cached answer and a fresh search, made under the same read lock, so that no change came in between. */
    public record Compared(List<Long> cached, List<Long> fresh) {
        public boolean same() {
            return cached.equals(fresh);
        }
    }

    /** An answer of the cache, whether it was stored before, and the products in it, all from one index state. */
    public record Answer(List<Long> ids, boolean fromCache, Map<Long, ShopProduct> products) {
    }

    /**
     * For the demo (M5): the cache's answer, and the two lists of a fresh search with their fusion, all made under one
     * read lock. So {@code fresh} must equal the cached IDs; the page shows whether it does.
     */
    public record Explained(Answer cached, List<ScoredId> text, List<ScoredId> vector, List<Long> fresh,
                            Map<Long, ShopProduct> products) {
    }

    /**
     * A change as the relay applied it, and how many cached answers it deleted. {@code cacheEmptied}: scoring failed, and
     * the cache emptied itself (D17).
     */
    public record AppliedChange(long seq, long productId, String kind, long deletedFromCache, boolean cacheEmptied, long epoch) {
    }

    static final int RECENT_CHANGES = 20;

    private final Settings settings;
    private final ProductStore store;
    private final LuceneCatalog catalog;
    private final TextAnalysis analysis;
    private final int dimensions;
    private final CrashPoints crash;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
    private final Object cacheLock = new Object();
    private final SmallEntryCache cache;
    private Thread relay;
    private volatile boolean stopping;
    private volatile Throwable relayFailure;
    // Written only by the thread that applies changes; read by stats() in other threads.
    private volatile long applied;
    private volatile long duplicates;
    private volatile long gaps;
    private volatile long scoringFailures;
    private volatile long rebuilds;
    private volatile long maxMicrosToApply;
    private volatile long relayRetries;
    private final ArrayDeque<AppliedChange> recent = new ArrayDeque<>();
    private long deletedByThisChange; // only under cacheLock

    private Pipeline(DataSource database, Directory index, int dimensions, Settings settings, CrashPoints crash,
                     UnaryOperator<Scoring> forCache) {
        this.settings = settings;
        this.crash = crash;
        this.dimensions = dimensions;
        this.analysis = new TextAnalysis();
        ProductStore.createTables(database);
        this.store = new ProductStore(database, dimensions, crash);
        boolean hasCommit = LuceneCatalog.hasCommit(index);
        // New small segments stay in memory until the commit; on Windows, writing each one to disk took about 300 ms.
        // Only a commit has to be on disk, so a crash loses the same as without this.
        this.catalog = LuceneCatalog.openForPipeline(new NRTCachingDirectory(index, 4, 32), analysis, settings.changesPerEpoch());
        try {
            if (!hasCommit) {
                ProductStore.Snapshot snapshot = store.snapshot();
                catalog.rebuild(snapshot.products(), snapshot.lastSeqs(), snapshot.seq());
                crash.reached("start: after the rebuild, before its commit");
                catalog.commit();
                rebuilds++;
            }
            if (catalog.seq() > store.lastSeq()) {
                throw new IllegalStateException("the index has change " + catalog.seq() + ", the database only "
                        + store.lastSeq() + ": it belongs to another database");
            }
            while (applyAvailable() > 0) { // the changes after the last commit; no search is served yet
            }
            if (catalog.dimensions() != 0 && catalog.dimensions() != dimensions) {
                // Checked before the store is handed out: it would accept products that the index can never take.
                throw new IllegalArgumentException("the index has vectors of length " + catalog.dimensions() + ", not " + dimensions);
            }
            crash.reached("start: before the first epoch");
            catalog.startEpoch();
        } catch (RuntimeException | Error e) {
            catalog.closeWithoutCommit();
            store.close();
            throw e;
        }
        this.cache = new SmallEntryCache(new CacheConfig(settings.topK(), settings.depthL(), 0, settings.rrfConstant(), RefillPolicy.LAZY),
                new PausingBackend(), forCache.apply(catalog.scoring()), settings.cachedEntries(), entry -> 1, (key, why) -> {
                    if (why == SmallEntryCache.Removal.CHANGED) {
                        deletedByThisChange++;
                    }
                });
    }

    /**
     * Opens the index in the folder and catches up with the database. Without a commit in the folder, the index is rebuilt
     * from the database first. Then a new statistics epoch starts, with an empty cache.
     */
    public static Pipeline start(DataSource database, Directory index, int dimensions, Settings settings) {
        return new Pipeline(database, index, dimensions, settings, CrashPoints.NONE, UnaryOperator.identity());
    }

    /** For tests: with crash points, and a way to make the cache's scoring fail. */
    static Pipeline start(DataSource database, Directory index, int dimensions, Settings settings, CrashPoints crash,
                          UnaryOperator<Scoring> forCache) {
        return new Pipeline(database, index, dimensions, settings, crash, forCache);
    }

    /** The only way to change products: through the store, which writes the outbox (D17). */
    public ProductStore store() {
        return store;
    }

    /** The top K for the query, from the cache or from a search that is then stored. */
    public List<Long> search(Query query) {
        checkLength(query);
        lock.readLock().lock();
        try {
            synchronized (cacheLock) {
                return cache.get(query);
            }
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Like {@link #search}, and says whether the answer was in the cache, with the products of the answer. */
    public Answer answer(Query query) {
        checkLength(query);
        lock.readLock().lock();
        try {
            Answer a = cached(query);
            return new Answer(a.ids(), a.fromCache(), catalog.products(a.ids()));
        } finally {
            lock.readLock().unlock();
        }
    }

    /** See {@link Explained}. The searches for the two lists are not counted as hits or misses. */
    public Explained explain(Query query) {
        checkLength(query);
        lock.readLock().lock();
        try {
            Answer a = cached(query);
            List<ScoredId> text = catalog.search(query, ListKind.TEXT, settings.depthL());
            List<ScoredId> vector = catalog.search(query, ListKind.VECTOR, settings.depthL());
            List<Long> fresh = Rrf.fuse(ids(text), ids(vector), settings.depthL(), settings.topK(), settings.rrfConstant());
            List<Long> all = new ArrayList<>(a.ids());
            all.addAll(ids(text));
            all.addAll(ids(vector));
            return new Explained(new Answer(a.ids(), a.fromCache(), Map.of()), text, vector, fresh, catalog.products(all));
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Called under the read lock. A hit is a read that did not search: the cache's hit count went up. */
    private Answer cached(Query query) {
        synchronized (cacheLock) {
            long hits = cache.stats().hits();
            List<Long> ids = cache.get(query);
            return new Answer(ids, cache.stats().hits() > hits, Map.of());
        }
    }

    public Settings settings() {
        return settings;
    }

    /** For checks: the cached answer and a fresh search, with no change in between. */
    public Compared compare(Query query) {
        checkLength(query);
        lock.readLock().lock();
        try {
            List<Long> cached;
            synchronized (cacheLock) {
                cached = cache.get(query);
            }
            return new Compared(cached, fresh(query));
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Also on an empty catalogue: the cache would keep an answer to a query that later searches refuse. */
    private void checkLength(Query query) {
        if (query.vector().length != dimensions) {
            throw new IllegalArgumentException("query " + query.key() + " has a vector of length " + query.vector().length
                    + ", the products have " + dimensions);
        }
    }

    private List<Long> fresh(Query query) {
        List<Long> text = ids(catalog.search(query, ListKind.TEXT, settings.depthL()));
        List<Long> vector = ids(catalog.search(query, ListKind.VECTOR, settings.depthL()));
        return Rrf.fuse(text, vector, settings.depthL(), settings.topK(), settings.rrfConstant());
    }

    /**
     * Applies the next batch of outbox rows, in order, and commits the index with the number of the last one. Returns how
     * many rows were applied. Called by the relay thread, and by tests directly.
     */
    public int applyAvailable() {
        List<OutboxRow> rows = store.after(catalog.seq(), settings.batch());
        crash.reached("relay: after reading a batch");
        int count = apply(rows);
        if (count > 0) {
            crash.reached("relay: before the index commit");
            catalog.commit(); // outside the lock: searches need not wait for the disk
            crash.reached("relay: after the index commit");
        }
        return count;
    }

    /**
     * Applies the rows that follow the last applied number without a gap. Package-private, so tests can deliver twice.
     * The number is checked under the write lock, so two callers with the same batch still apply each row once.
     */
    int apply(List<OutboxRow> rows) {
        int count = 0;
        for (OutboxRow row : rows) {
            lock.writeLock().lock();
            try {
                long last = catalog.seq();
                if (row.seq() <= last) {
                    duplicates++;
                    continue;
                }
                if (row.seq() != last + 1) {
                    gaps++; // never skip: wait until the missing change is visible
                    break;
                }
                applyOne(row);
            } finally {
                lock.writeLock().unlock();
            }
            count++;
        }
        return count;
    }

    private void applyOne(OutboxRow row) {
        Change change;
        if (row.after() == null) {
            catalog.delete(row.seq(), row.productId());
            change = new Change.Delete(row.seq(), row.productId());
        } else {
            catalog.upsert(row.seq(), row.after());
            change = new Change.Upsert(row.seq(), row.after().analyzed(analysis));
        }
        catalog.refresh(); // after every change; once per batch would be faster (D17, note for M6)
        applied++;
        long micros = System.currentTimeMillis() * 1000 - row.committedAtMicros();
        maxMicrosToApply = Math.max(maxMicrosToApply, micros);
        crash.reached("relay: after the index change, before the cache");
        long deleted = 0;
        boolean emptied = false;
        if (cache != null) { // null while catching up at the start
            Product before = row.before() == null ? null : row.before().analyzed(analysis);
            try {
                synchronized (cacheLock) {
                    deletedByThisChange = 0;
                    try {
                        cache.apply(change, before);
                    } finally {
                        deleted = deletedByThisChange;
                    }
                }
            } catch (RuntimeException | Error e) { // the cache treats both alike
                if (e instanceof CrashPoints.SimulatedCrash) {
                    throw e;
                }
                emptied = true;
                scoringFailures++; // the cache has emptied itself; the index has the change, so go on
            }
        }
        remember(new AppliedChange(row.seq(), row.productId(),
                row.after() == null ? "delete" : row.before() == null ? "add" : "update", deleted, emptied, catalog.epoch()));
        crash.reached("relay: after the cache");
    }

    /**
     * Starts a thread that applies new outbox rows as they come, and waits {@code pollMillis} when there are none. After a
     * database error it waits and tries again: a lost connection must not stop the relay. Any other error stops it, and
     * then it can be started again.
     */
    public synchronized void startRelay(long pollMillis) {
        if (relay != null && relay.isAlive()) {
            throw new IllegalStateException("the relay runs already");
        }
        relayFailure = null;
        relay = Thread.ofPlatform().name("relay").daemon().start(() -> {
            try {
                while (!stopping) {
                    int applied;
                    try {
                        applied = applyAvailable();
                    } catch (ProductStore.StoreException e) { // the connection is closed, not kept; the next try gets another
                        relayRetries++;
                        applied = 0;
                    }
                    if (applied == 0) {
                        Thread.sleep(pollMillis);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | Error e) {
                relayFailure = e;
            }
        });
    }

    /** The error that stopped the relay thread, or null. */
    public Throwable relayFailure() {
        return relayFailure;
    }

    private synchronized void stopRelay() {
        stopping = true;
        if (relay != null) {
            try {
                relay.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public Stats stats() {
        lock.readLock().lock();
        try {
            return new Stats(catalog.seq(), store.lastSeq(), applied, duplicates, gaps, scoringFailures, cache.emptiedAfterErrors(),
                    catalog.epoch(), rebuilds, maxMicrosToApply, relayRetries);
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Hits and misses of the cache. Searches made only for checks or for the demo's lists are not in them. */
    public CacheStats cacheStats() {
        synchronized (cacheLock) {
            return cache.stats();
        }
    }

    private void remember(AppliedChange change) {
        synchronized (recent) {
            recent.addFirst(change);
            if (recent.size() > RECENT_CHANGES) {
                recent.removeLast();
            }
        }
    }

    /** The last 20 applied changes, the newest first. */
    public List<AppliedChange> recentChanges() {
        synchronized (recent) {
            return List.copyOf(recent);
        }
    }

    /** Every live product in the index with the number of the change that wrote it. For checks. */
    public Map<Long, Long> indexContents() {
        lock.readLock().lock();
        try {
            return catalog.lastSeqs();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Stops the relay, commits the index and closes it. */
    @Override
    public void close() {
        stopRelay();
        lock.writeLock().lock();
        try {
            catalog.commit();
            catalog.close();
            store.close();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** For tests: ends as a crash would. The relay stops, and the index loses everything after its last commit. */
    void crash() {
        stopRelay();
        catalog.closeWithoutCommit();
        store.close(); // a crash closes the connections; open transactions roll back
    }

    private static List<Long> ids(List<ScoredId> list) {
        return list.stream().map(ScoredId::productId).toList();
    }

    /** The catalogue as the cache sees it, with a point between the searches of a miss and storing its answer. */
    private final class PausingBackend implements SearchBackend {
        @Override
        public List<ScoredId> search(Query query, ListKind kind, int limit) {
            List<ScoredId> result = catalog.search(query, kind, limit);
            if (kind == ListKind.VECTOR) {
                crash.reached("search: a miss after its searches, before storing");
            }
            return result;
        }

        @Override
        public long epoch() {
            return catalog.epoch();
        }

        @Override
        public long seq() {
            return catalog.seq();
        }
    }

    /** Products that differ between the database and the index. Empty if they agree. For checks after a restart. */
    public static List<String> differences(ProductStore.Snapshot database, Map<Long, Long> index) {
        List<String> out = new ArrayList<>();
        Map<Long, Long> expected = new HashMap<>();
        for (int i = 0; i < database.products().size(); i++) {
            ShopProduct p = database.products().get(i);
            expected.put(p.id(), database.lastSeqs().get(i));
        }
        expected.forEach((id, seq) -> {
            if (!seq.equals(index.get(id))) {
                out.add("product " + id + ": database change " + seq + ", index " + index.get(id));
            }
        });
        index.keySet().stream().filter(id -> !expected.containsKey(id)).forEach(id -> out.add("product " + id + " only in the index"));
        return out;
    }
}
