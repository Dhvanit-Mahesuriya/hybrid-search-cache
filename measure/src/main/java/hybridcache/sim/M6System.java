package hybridcache.sim;

import hybridcache.core.CacheConfig;
import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.SmallEntryCache;
import hybridcache.pipeline.CrashPoints;
import hybridcache.pipeline.Pipeline;
import hybridcache.pipeline.ProductStore;
import hybridcache.search.EsciData;
import hybridcache.search.EsciTraffic;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.ShopProduct;
import hybridcache.search.TextAnalysis;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.lang.ref.Reference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.store.NRTCachingDirectory;

/**
 * The measurements of D19, sections 3 to 6, on the real system: one harness (change 4 of the student).
 * <pre>
 * speed   --data DIR --work DIR --out FILE   section 3: time per search, hits and misses apart
 * lock    --data DIR --work DIR --out FILE   section 4: searches per second with 1, 2, 4 and 8 readers
 * memory  --data DIR --work DIR --out FILE   section 5: bytes per cache entry, measured and counted
 * refresh --data DIR --work DIR --out FILE   section 6: time per change: index update, refresh, cache
 * </pre>
 * Sections 3 and 4 use the pipeline of M4 as the Rank Lab runs it: PostgreSQL (fsync and synchronous_commit on), the
 * outbox and the relay, the index on disk under the pipeline's NRTCachingDirectory, Pipeline.Settings.defaults(). The
 * products and queries are those of D16 (seed 402, with the real filters), as in the savings runs; the traffic is that of
 * cell alpha 0.9, seed 500, without changes. Every number is written as it comes; nothing is chosen after a result.
 */
public final class M6System {
    static final long SEED = 500;
    static final double ALPHA = 0.9;
    static final int PRODUCTS = 100_000;

    private M6System() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> o = M6Main.options(args);
        long started = System.nanoTime();
        Path work = Path.of(o.get("work"));
        if (!work.toAbsolutePath().toString().toUpperCase(Locale.ROOT).startsWith("D:")) {
            throw new IllegalArgumentException("work files go to D: only");
        }
        Files.createDirectories(work);
        EsciData data = EsciData.load(Path.of(o.get("data")), new TextAnalysis());
        List<String> lines = switch (args[0]) {
            case "speed" -> speed(data, work, Integer.parseInt(o.getOrDefault("warmup", "20000")),
                    Integer.parseInt(o.getOrDefault("measured", "50000")));
            case "lock" -> lock(data, work, Integer.parseInt(o.getOrDefault("repeats", "3")), Integer.parseInt(o.getOrDefault("warmup-s", "20")),
                    Integer.parseInt(o.getOrDefault("measure-s", "30")));
            case "memory" -> memory(data, work, Integer.parseInt(o.getOrDefault("repeats", "3")));
            case "refresh" -> refresh(data, work, Integer.parseInt(o.getOrDefault("changes", "2000")));
            default -> throw new IllegalArgumentException("mode: speed | lock | memory | refresh");
        };
        List<String> out = new ArrayList<>();
        out.add("# M6, D19 section " + switch (args[0]) {
            case "speed" -> "3";
            case "lock" -> "4";
            case "memory" -> "5";
            default -> "6";
        } + ". Real ESCI products and queries; simulated prices, popularity, traffic and changes.");
        out.add("# " + RunEnvironment.describe(args, (System.nanoTime() - started) / 1e9) + " vectorModule="
                + ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent() + " gc="
                + java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().getFirst().getName());
        out.addAll(lines);
        Files.write(Path.of(o.get("out")), out);
        out.forEach(System.out::println);
        System.exit(0); // the pipeline's relay and PostgreSQL are closed; nothing else is to wait for
    }

    // ---------------------------------------------------------------- the pipeline of M4, as in the Rank Lab

    /** PostgreSQL, the index folder and the pipeline. {@link #restart} gives a new pipeline with an empty cache. */
    static final class System6 implements AutoCloseable {
        private final EmbeddedPostgres postgres;
        private final Path index;
        private final int dims;
        private final EsciTraffic traffic;
        private final double loadSeconds;
        private double startSeconds;
        private Pipeline pipeline;

        System6(EmbeddedPostgres postgres, Path index, int dims, EsciTraffic traffic, double loadSeconds) throws IOException {
            this.postgres = postgres;
            this.index = index;
            this.dims = dims;
            this.traffic = traffic;
            this.loadSeconds = loadSeconds;
            restart();
        }

        /** Closes the pipeline (its relay stops, the index is committed) and starts it again, as the Rank Lab starts. */
        void restart() throws IOException {
            if (pipeline != null) {
                if (pipeline.relayFailure() != null) {
                    throw new IllegalStateException("the relay stopped", pipeline.relayFailure());
                }
                pipeline.close();
            }
            long t = System.nanoTime();
            pipeline = Pipeline.start(postgres.getPostgresDatabase(), FSDirectory.open(index), dims, Pipeline.Settings.defaults());
            startSeconds = (System.nanoTime() - t) / 1e9;
            pipeline.startRelay(10); // as the Rank Lab
        }

        Pipeline pipeline() {
            return pipeline;
        }

        EsciTraffic traffic() {
            return traffic;
        }

        double loadSeconds() {
            return loadSeconds;
        }

        double startSeconds() {
            return startSeconds;
        }

        @Override
        public void close() throws IOException {
            if (pipeline.relayFailure() != null) {
                throw new IllegalStateException("the relay stopped", pipeline.relayFailure());
            }
            pipeline.close();
            postgres.close();
        }
    }

    static System6 startPipeline(EsciData data, Path work) throws IOException {
        Path state = work.resolve("state-" + System.currentTimeMillis());
        Files.createDirectories(state);
        EmbeddedPostgres postgres = EmbeddedPostgres.builder()
                .setOverrideWorkingDirectory(work.resolve("postgres").toFile())
                .setDataDirectory(state.resolve("database"))
                .setCleanDataDirectory(true)
                .setServerConfig("fsync", "on") // as the Rank Lab (D18)
                .setServerConfig("synchronous_commit", "on")
                .setServerConfig("listen_addresses", "127.0.0.1")
                .start();
        DataSource database = postgres.getPostgresDatabase();
        EsciTraffic traffic = EsciTraffic.open(data, PRODUCTS, "BALANCED", M6Traffic.changeSeed(SEED));
        int dims = traffic.startingProducts().getFirst().vector().length;
        ProductStore.createTables(database);
        long t = System.nanoTime();
        try (ProductStore store = new ProductStore(database, dims, CrashPoints.NONE)) {
            store.loadInitial(traffic.startingProducts());
        }
        double load = (System.nanoTime() - t) / 1e9;
        return new System6(postgres, state.resolve("index"), dims, traffic, load);
    }

    static M6Traffic reads(EsciTraffic traffic, long requests) {
        return new M6Traffic(traffic, null, new TextAnalysis(), ALPHA, 0, SEED, requests); // rate 0: the helper is never used
    }

    // ---------------------------------------------------------------- section 3

    /** D19: 20,000 warm-up reads and 50,000 measured reads; other values only for a smoke test. */
    static List<String> speed(EsciData data, Path work, int warmup, int measured) throws IOException {
        List<String> out = new ArrayList<>();
        try (System6 s = startPipeline(data, work)) {
            Times hits = new Times();
            Times misses = new Times();
            M6Traffic reads = reads(s.traffic(), warmup + measured);
            int i = 0;
            while (reads.hasNext()) {
                Query q = ((Event.Read) reads.next()).query();
                long t = System.nanoTime();
                Pipeline.Answer a = s.pipeline().answer(q);
                long nanos = System.nanoTime() - t;
                if (i++ >= warmup) {
                    (a.fromCache() ? hits : misses).add(nanos);
                }
            }
            out.add(String.format(Locale.ROOT, "{\"part\":\"setup\",\"products\":%d,\"firstLoadSeconds\":%.1f,\"pipelineStartSeconds\":%.1f,"
                    + "\"warmupReads\":%d,\"measuredReads\":%d}", PRODUCTS, s.loadSeconds(), s.startSeconds(), warmup, measured));
            out.add(hits.json("{\"part\":\"speed\",\"kind\":\"hit\""));
            out.add(misses.json("{\"part\":\"speed\",\"kind\":\"miss\""));
        }
        return out;
    }

    // ---------------------------------------------------------------- section 4

    static List<String> lock(EsciData data, Path work, int repeats, int warmupSeconds, int measureSeconds) throws Exception {
        List<String> out = new ArrayList<>();
        try (System6 s = startPipeline(data, work)) {
            out.add(String.format(Locale.ROOT, "{\"part\":\"setup\",\"products\":%d,\"firstLoadSeconds\":%.1f,\"pipelineStartSeconds\":%.1f,"
                    + "\"warmupSeconds\":%d,\"measureSeconds\":%d,\"repeats\":%d}", PRODUCTS, s.loadSeconds(), s.startSeconds(),
                    warmupSeconds, measureSeconds, repeats));
            M6Traffic ranks = reads(s.traffic(), 0);
            Set<String> top = new HashSet<>();
            List<Query> topQueries = new ArrayList<>();
            for (int r = 0; top.size() < 1_000; r++) {
                Query q = ranks.queryAtRank(r);
                if (top.add(q.key())) {
                    topQueries.add(q);
                }
            }
            for (boolean changes : new boolean[] {false, true}) {
                for (boolean hitsOnly : new boolean[] {false, true}) {
                    for (int threads : new int[] {1, 2, 4, 8}) {
                        for (int repeat = 1; repeat <= repeats; repeat++) {
                            s.restart(); // every run starts with an empty cache, in a new epoch
                            if (hitsOnly) {
                                topQueries.forEach(s.pipeline()::search); // all in the cache before the start
                            }
                            out.add(lockRun(s, threads, hitsOnly ? top : null, changes, repeat, warmupSeconds, measureSeconds));
                            System.out.println(out.getLast());
                        }
                    }
                }
            }
        }
        return out;
    }

    static String lockRun(System6 s, int threads, Set<String> onlyThese, boolean changes, int repeat, int warmupSeconds,
                          int measureSeconds) throws InterruptedException {
        AtomicBoolean measuring = new AtomicBoolean(false);
        AtomicBoolean stop = new AtomicBoolean(false);
        Times[] times = new Times[threads];
        long[] hits = new long[threads];
        List<Thread> readers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int me = i;
            times[i] = new Times();
            // Every reader: the popularity order of seed 500, with its own stream of draws (reader 0: that of seed 500).
            M6Traffic reads = new M6Traffic(s.traffic(), null, new TextAnalysis(), ALPHA, 0, SEED,
                    i == 0 ? Workload.subSeed(SEED, 3) : Workload.subSeed(SEED, 100 + i), Long.MAX_VALUE);
            readers.add(Thread.ofPlatform().name("reader-" + i).start(() -> {
                while (!stop.get()) {
                    Query q = ((Event.Read) reads.next()).query();
                    if (onlyThese != null && !onlyThese.contains(q.key())) {
                        continue;
                    }
                    long t = System.nanoTime();
                    Pipeline.Answer a = s.pipeline().answer(q);
                    long nanos = System.nanoTime() - t;
                    if (measuring.get()) {
                        times[me].add(nanos);
                        if (a.fromCache()) {
                            hits[me]++;
                        }
                    }
                }
            }));
        }
        AtomicLong written = new AtomicLong();
        Thread writer = null;
        if (changes) {
            ProductStore store = s.pipeline().store();
            writer = Thread.ofPlatform().name("changes").start(() -> {
                long next = System.nanoTime();
                while (!stop.get()) {
                    EsciTraffic.Write w = s.traffic().nextChange();
                    if (w.after() == null) {
                        store.delete(w.productId());
                    } else {
                        store.upsert(w.after());
                    }
                    written.incrementAndGet();
                    next += 100_000_000L; // 10 changes per second
                    long wait = next - System.nanoTime();
                    if (wait > 0) {
                        try {
                            Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            });
        }
        Thread.sleep(warmupSeconds * 1000L);
        long appliedBefore = s.pipeline().stats().applied();
        long writtenBefore = written.get();
        long t0 = System.nanoTime();
        measuring.set(true);
        Thread.sleep(measureSeconds * 1000L);
        measuring.set(false);
        double seconds = (System.nanoTime() - t0) / 1e9;
        long appliedDuring = s.pipeline().stats().applied() - appliedBefore;
        long writtenDuring = written.get() - writtenBefore;
        stop.set(true);
        for (Thread r : readers) {
            r.join();
        }
        if (writer != null) {
            writer.join();
        }
        Times all = new Times();
        long allHits = 0;
        for (int i = 0; i < threads; i++) {
            all.addAll(times[i]);
            allHits += hits[i];
        }
        return all.json(String.format(Locale.ROOT, "{\"part\":\"lock\",\"threads\":%d,\"traffic\":\"%s\",\"changes\":%b,\"repeat\":%d,"
                        + "\"seconds\":%.2f,\"searchesPerSecond\":%.1f,\"hitsPerSecond\":%.1f,\"changesWritten\":%d,\"changesApplied\":%d,"
                        + "\"lagAtEnd\":%d", threads, onlyThese == null ? "normal" : "hits-only", changes, repeat, seconds,
                all.count() / seconds, allHits / seconds, writtenDuring, appliedDuring, s.pipeline().stats().lag()));
    }

    // ---------------------------------------------------------------- section 5

    /**
     * Bytes per entry: the used heap after repeated full collections, before and after filling a cache with the queries in
     * order of popularity until its budget is full, divided by its entries. The cache gets a new copy of each query, made
     * after the first measurement, as a server gets it from a request: what the cache keeps of a query (its vector too)
     * is counted for it, and a copy it does not keep is freed before the second measurement. One filling of each kind before the
     * repeats warms up the index and the JVM; it is not counted.
     */
    static List<String> memory(EsciData data, Path work, int repeats) throws IOException {
        List<String> out = new ArrayList<>();
        TextAnalysis analysis = new TextAnalysis();
        EsciTraffic traffic = EsciTraffic.open(data, PRODUCTS, "BALANCED", M6Traffic.changeSeed(SEED));
        Path index = work.resolve("index-" + System.currentTimeMillis());
        try (LuceneCatalog catalog = new LuceneCatalog(FSDirectory.open(index), analysis, 10_000)) {
            long seq = 0;
            for (ShopProduct p : traffic.startingProducts()) {
                catalog.upsert(++seq, p);
            }
            catalog.startEpoch();
            M6Traffic ranks = reads(traffic, 0);
            List<Query> order = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (int r = 0; r < traffic.queries().size(); r++) {
                Query q = ranks.queryAtRank(r);
                if (seen.add(q.key())) {
                    order.add(q);
                }
            }
            long budget = M6Cell.mainBudgetBytes();
            EntrySize size = MemoryModel.counting(D14.VECTOR_DIMS, D14.LIST_ENTRY_BYTES);
            for (int repeat = 0; repeat <= repeats; repeat++) { // D19: 3 repeats
                for (String kind : List.of("small-only", "delete-affected")) {
                    long before = usedHeap();
                    Strategy cache = kind.equals("small-only") ? new SmallOnlyCache(D14.PARAMS, catalog.scoring(), catalog, budget, size)
                            : new DeleteAffectedCache(D14.PARAMS, catalog.scoring(), catalog, budget, size);
                    long now = 0;
                    for (Query q : order) {
                        // A copy made after "before": what the cache keeps of it is counted, a copy it drops is not.
                        cache.read(copy(q), now++);
                    }
                    long after = usedHeap();
                    long entries = cache.entries();
                    long counted = cache.accountedBytes();
                    Reference.reachabilityFence(cache);
                    if (repeat > 0) {
                        out.add(String.format(Locale.ROOT, "{\"part\":\"memory\",\"strategy\":\"%s\",\"repeat\":%d,\"entries\":%d,"
                                        + "\"budgetBytes\":%d,\"countedBytes\":%d,\"measuredBytes\":%d,\"countedPerEntry\":%.1f,"
                                        + "\"measuredPerEntry\":%.1f}", kind, repeat, entries, budget, counted, after - before,
                                counted / (double) entries, (after - before) / (double) entries));
                        System.out.println(out.getLast());
                    }
                }
            }
        }
        deleteIndex(index);
        return out;
    }

    /** A copy of the query that shares nothing with the original. */
    static Query copy(Query q) {
        Set<String> terms = new LinkedHashSet<>();
        for (String t : q.terms()) {
            terms.add(new String(t.toCharArray()));
        }
        return new Query(new String(q.key().toCharArray()), terms, q.vector().clone(),
                new Filter(q.filter().category(), q.filter().minPriceCents(), q.filter().maxPriceCents()));
    }

    static long usedHeap() {
        Runtime rt = Runtime.getRuntime();
        long used = Long.MAX_VALUE;
        for (int i = 0; i < 6; i++) {
            System.gc();
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            used = Math.min(used, rt.totalMemory() - rt.freeMemory());
        }
        return used;
    }

    // ---------------------------------------------------------------- section 6

    /**
     * The steps of Pipeline.applyOne, timed one by one, on the pipeline's kind of catalogue (openForPipeline, under the
     * pipeline's NRTCachingDirectory(4, 32) on FSDirectory) and the pipeline's cache (Settings.defaults()). The pipeline
     * itself is not changed (D19): its own code is not timed, only the same calls in the same order. A commit after every
     * 100 changes, as the pipeline's batch, is timed apart. D19: 2,000 changes; other values only for a smoke test.
     */
    static List<String> refresh(EsciData data, Path work, int changes) throws IOException {
        List<String> out = new ArrayList<>();
        TextAnalysis analysis = new TextAnalysis();
        EsciTraffic traffic = EsciTraffic.open(data, PRODUCTS, "BALANCED", M6Traffic.changeSeed(SEED));
        Path index = work.resolve("index-" + System.currentTimeMillis());
        Pipeline.Settings settings = Pipeline.Settings.defaults();
        try (LuceneCatalog catalog = LuceneCatalog.openForPipeline(new NRTCachingDirectory(FSDirectory.open(index), 4, 32), analysis,
                settings.changesPerEpoch())) {
            List<ShopProduct> products = traffic.startingProducts();
            List<Long> lastSeqs = new ArrayList<>();
            for (int i = 1; i <= products.size(); i++) {
                lastSeqs.add((long) i);
            }
            catalog.rebuild(products, lastSeqs, products.size());
            catalog.commit();
            catalog.startEpoch();
            SmallEntryCache cache = new SmallEntryCache(new CacheConfig(settings.topK(), settings.depthL(), 0, settings.rrfConstant(),
                    RefillPolicy.LAZY), catalog, catalog.scoring(), settings.cachedEntries(), entry -> 1, (key, why) -> { });
            M6Traffic reads = reads(traffic, 20_000);
            while (reads.hasNext()) {
                cache.get(((Event.Read) reads.next()).query());
            }
            int cached = cache.size();
            Times update = new Times();
            Times refresh = new Times();
            Times inCache = new Times();
            Times whole = new Times();
            Times commit = new Times();
            long seq = catalog.seq();
            for (int i = 0; i < changes; i++) {
                EsciTraffic.Write w = traffic.nextChange();
                seq++;
                long t0 = System.nanoTime();
                Change change;
                if (w.after() == null) {
                    catalog.delete(seq, w.productId());
                    change = new Change.Delete(seq, w.productId());
                } else {
                    catalog.upsert(seq, w.after());
                    change = new Change.Upsert(seq, w.after().analyzed(analysis));
                }
                long t1 = System.nanoTime();
                catalog.refresh();
                long t2 = System.nanoTime();
                Product before = w.before() == null ? null : w.before().analyzed(analysis);
                cache.apply(change, before);
                long t3 = System.nanoTime();
                update.add(t1 - t0);
                refresh.add(t2 - t1);
                inCache.add(t3 - t2);
                whole.add(t3 - t0);
                if ((i + 1) % settings.batch() == 0) {
                    long c = System.nanoTime();
                    catalog.commit();
                    commit.add(System.nanoTime() - c);
                }
            }
            out.add(String.format(Locale.ROOT, "{\"part\":\"refresh\",\"products\":%d,\"changes\":%d,\"mix\":\"BALANCED\","
                    + "\"cachedAtStart\":%d,\"cachedAtEnd\":%d,\"epochAtEnd\":%d}", PRODUCTS, changes, cached, cache.size(), catalog.epoch()));
            out.add(update.json("{\"part\":\"refresh\",\"step\":\"index update\""));
            out.add(refresh.json("{\"part\":\"refresh\",\"step\":\"reader refresh\""));
            out.add(inCache.json("{\"part\":\"refresh\",\"step\":\"cache\""));
            out.add(whole.json("{\"part\":\"refresh\",\"step\":\"all three\""));
            out.add(commit.json("{\"part\":\"refresh\",\"step\":\"commit, once per 100 changes\""));
        }
        deleteIndex(index);
        return out;
    }

    static void deleteIndex(Path index) throws IOException {
        if (!index.getFileName().toString().startsWith("index-")) {
            throw new IllegalStateException("refusing to delete " + index);
        }
        try (Stream<Path> files = Files.list(index)) {
            for (Path f : files.toList()) {
                Files.delete(f);
            }
        }
        Files.delete(index);
    }

    /** Every measured time, kept, so that exact percentiles can be given (at most a few million values per run). */
    static final class Times {
        private long[] values = new long[1 << 12];
        private int n;

        void add(long nanos) {
            if (n == values.length) {
                values = Arrays.copyOf(values, n * 2);
            }
            values[n++] = nanos;
        }

        void addAll(Times other) {
            for (int i = 0; i < other.n; i++) {
                add(other.values[i]);
            }
        }

        int count() {
            return n;
        }

        /** The value at quantile q of the sorted values (nearest rank). */
        long quantile(double q) {
            if (n == 0) {
                return 0;
            }
            long[] sorted = Arrays.copyOf(values, n);
            Arrays.sort(sorted);
            int rank = (int) Math.ceil(q * n);
            return sorted[Math.max(0, Math.min(n - 1, rank - 1))];
        }

        String json(String prefix) {
            double mean = 0;
            for (int i = 0; i < n; i++) {
                mean += values[i];
            }
            mean = n == 0 ? 0 : mean / n;
            return prefix + String.format(Locale.ROOT, ",\"count\":%d,\"meanMicros\":%.1f,\"p50Micros\":%.1f,\"p95Micros\":%.1f,"
                    + "\"p99Micros\":%.1f}", n, mean / 1000, quantile(0.50) / 1000.0, quantile(0.95) / 1000.0, quantile(0.99) / 1000.0);
        }
    }
}
