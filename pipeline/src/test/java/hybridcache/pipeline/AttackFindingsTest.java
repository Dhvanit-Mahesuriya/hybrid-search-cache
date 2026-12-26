package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import hybridcache.core.Scoring;
import hybridcache.pipeline.CrashPoints.SimulatedCrash;
import hybridcache.search.ShopProduct;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The findings of the attack at the end of M4 (docs/CORRECTNESS.md, "M4"). An independent review wrote the first version of each
 * test; each failed on the code before the fix.
 */
class AttackFindingsTest {
    private static final float[] EAST = {1, 0, 0, 0};
    private static TestDatabase db;
    @TempDir
    Path folder;

    @BeforeAll
    static void start() {
        db = TestDatabase.start();
    }

    @AfterAll
    static void stop() {
        db.close();
    }

    @BeforeEach
    void empty() {
        Products.emptySchema(db.dataSource());
    }

    static ShopProduct product(long id, String text) {
        return new ShopProduct(id, text, EAST, 100, 0);
    }

    private static void waitForNoLag(Pipeline pipeline) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (stats(pipeline).lag() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
    }

    /** stats() reads the database too; a dead kept connection fails once and is then closed. */
    private static Pipeline.Stats stats(Pipeline pipeline) {
        for (int attempt = 1; ; attempt++) {
            try {
                return pipeline.stats();
            } catch (ProductStore.StoreException e) {
                if (attempt == 20) {
                    throw e;
                }
            }
        }
    }

    /** Finding 1: the cache treats an Error from scoring as a failure; the relay stopped on it, without counting it. */
    @Test
    void theRelayGoesOnAfterScoringFailsWithAnError() throws Exception {
        AtomicBoolean failNext = new AtomicBoolean(false);
        UnaryOperator<Scoring> forCache = s -> (kind, q, p) -> {
            if (failNext.getAndSet(false)) {
                throw new StackOverflowError("scoring failed");
            }
            return s.score(kind, q, p);
        };
        try (Directory index = FSDirectory.open(folder);
             Pipeline pipeline = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL, CrashPoints.NONE, forCache)) {
            for (long id = 1; id <= 5; id++) {
                pipeline.store().upsert(product(id, "red shoe " + id));
            }
            while (pipeline.applyAvailable() > 0) {
            }
            pipeline.search(new Query("red", Set.of("red"), EAST, Filter.ANY)); // one entry, so the next change is scored
            failNext.set(true);
            pipeline.startRelay(5);
            pipeline.store().upsert(product(6, "red boot"));
            pipeline.store().upsert(product(7, "blue mug"));
            waitForNoLag(pipeline);
            Pipeline.Stats stats = pipeline.stats();
            assertNull(pipeline.relayFailure(), "the relay stopped");
            assertEquals(7, stats.appliedSeq());
            assertEquals(1, stats.scoringFailures());
            assertEquals(1, stats.cacheEmptied());
        }
    }

    /** Finding 2: the kept connections are ended while PostgreSQL runs on; the relay stopped for good. */
    @Test
    void theRelayGoesOnAfterItsConnectionsAreEnded() throws Exception {
        try (Directory index = FSDirectory.open(folder);
             Pipeline pipeline = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL)) {
            pipeline.store().upsert(product(1, "red shoe"));
            pipeline.startRelay(20);
            waitForNoLag(pipeline);
            int ended = 0;
            try (Connection c = db.dataSource().getConnection(); Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT pg_terminate_backend(pid) FROM pg_stat_activity"
                         + " WHERE pid <> pg_backend_pid() AND backend_type = 'client backend'")) {
                while (r.next()) {
                    ended++;
                }
            }
            assertTrue(ended > 0);
            Thread.sleep(500);
            for (int attempt = 1; ; attempt++) { // a caller retries a failed write
                try {
                    pipeline.store().upsert(product(2, "blue mug"));
                    break;
                } catch (ProductStore.StoreException e) {
                    if (attempt == 20) {
                        throw e;
                    }
                }
            }
            waitForNoLag(pipeline);
            Pipeline.Stats stats = stats(pipeline);
            assertNull(pipeline.relayFailure(), "the relay stopped");
            assertEquals(2, stats.appliedSeq());
        }
    }

    /** Finding 3: a start with another vector length let the store accept a change that no start could apply again. */
    @Test
    void aStartWithAnotherVectorLengthIsRefusedBeforeAnythingIsWritten() throws Exception {
        try (Directory index = FSDirectory.open(folder)) {
            try (Pipeline p = Pipeline.start(db.dataSource(), index, 4, PipelineTest.SMALL)) {
                p.store().upsert(product(1, "red shoe"));
                p.store().upsert(product(2, "red boot")); // not applied yet: the next start catches up first
            }
            assertThrows(IllegalArgumentException.class, () -> Pipeline.start(db.dataSource(), index, 8, PipelineTest.SMALL));
            try (Pipeline again = Pipeline.start(db.dataSource(), index, 4, PipelineTest.SMALL)) {
                assertEquals(2, again.stats().appliedSeq());
                assertEquals(2, again.stats().databaseSeq());
            }
        }
    }

    /** Finding 4: with a batch of 0 the start read no rows and never caught up. */
    @Test
    void aBatchBelowOneIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new Pipeline.Settings(5, 20, 60, 30, 40, 0));
        assertThrows(IllegalArgumentException.class, () -> new Pipeline.Settings(5, 20, 60, 30, 0, 10));
    }

    /** Finding 5: on an empty catalogue a query of another length was answered and kept; later searches refused it. */
    @Test
    void aQueryOfAnotherLengthIsRefusedAlsoOnAnEmptyCatalogue() throws Exception {
        try (Directory index = FSDirectory.open(folder);
             Pipeline p = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL)) {
            Query wrong = new Query("q3", Set.of("red"), new float[] {1, 0, 0}, new Filter(3, 0, 1_000_000));
            assertThrows(IllegalArgumentException.class, () -> p.search(wrong));
            assertThrows(IllegalArgumentException.class, () -> p.compare(wrong));
        }
    }

    /** Finding 6: two callers with the same batch both applied each row; the counts were doubled. */
    @Test
    void twoCallersApplyEachChangeOnce() throws Exception {
        CyclicBarrier bothRead = new CyclicBarrier(2);
        AtomicBoolean armed = new AtomicBoolean(false);
        AtomicBoolean heldOnce = new AtomicBoolean(false);
        CrashPoints points = point -> {
            if (!armed.get()) {
                return;
            }
            try {
                if (point.equals("relay: after reading a batch")) {
                    bothRead.await(5, TimeUnit.SECONDS); // both callers hold the same batch
                } else if (point.equals("relay: after the index change, before the cache") && heldOnce.compareAndSet(false, true)) {
                    Thread.sleep(500); // under the write lock: the other caller waits for it
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (Directory index = FSDirectory.open(folder);
             Pipeline p = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL, points, UnaryOperator.identity())) {
            p.store().upsert(product(1, "red shoe"));
            p.store().upsert(product(2, "red boot"));
            armed.set(true);
            Future<Integer> a = threads.submit(p::applyAvailable);
            Future<Integer> b = threads.submit(p::applyAvailable);
            int sum = a.get(10, TimeUnit.SECONDS) + b.get(10, TimeUnit.SECONDS);
            armed.set(false);
            assertEquals(2, sum);
            assertEquals(2, p.stats().appliedSeq());
            assertEquals(2, p.stats().applied());
            assertEquals(2, p.stats().duplicatesIgnored());
        } finally {
            threads.shutdownNow();
        }
    }

    /** Suspected by the attack: an index kept while the database was replaced ignored every new change as a duplicate. */
    @Test
    void anIndexAheadOfTheDatabaseIsRefused() throws Exception {
        try (Directory index = FSDirectory.open(folder)) {
            try (Pipeline p = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL)) {
                for (long id = 1; id <= 3; id++) {
                    p.store().upsert(product(id, "red shoe"));
                }
                while (p.applyAvailable() > 0) {
                }
            }
            Products.emptySchema(db.dataSource()); // another, empty database
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL));
            assertTrue(e.getMessage().contains("another database"), e.getMessage());
        }
    }

    /** A relay that stopped on an error can be started again, and catches up. */
    @Test
    void aStoppedRelayCanBeStartedAgain() throws Exception {
        AtomicBoolean crashOnce = new AtomicBoolean(false);
        CrashPoints points = point -> {
            if (point.equals("relay: after reading a batch") && crashOnce.getAndSet(false)) {
                throw new SimulatedCrash(point);
            }
        };
        try (Directory index = FSDirectory.open(folder);
             Pipeline p = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL, points, UnaryOperator.identity())) {
            crashOnce.set(true);
            p.startRelay(5);
            long deadline = System.currentTimeMillis() + 10_000;
            while (p.relayFailure() == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertInstanceOf(SimulatedCrash.class, p.relayFailure());
            p.store().upsert(product(1, "red shoe"));
            p.startRelay(5);
            waitForNoLag(p);
            assertNull(p.relayFailure());
            assertEquals(1, p.stats().appliedSeq());
        }
    }
}
