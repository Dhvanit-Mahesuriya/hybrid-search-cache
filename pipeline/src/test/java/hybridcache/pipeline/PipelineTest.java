package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import hybridcache.core.Scoring;
import hybridcache.search.ShopProduct;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PipelineTest {
    static final Pipeline.Settings SMALL = new Pipeline.Settings(5, 20, 60, 30, 40, 25);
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

    private Pipeline pipeline(Directory index, CrashPoints crash, UnaryOperator<Scoring> forCache) {
        return Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, SMALL, crash, forCache);
    }

    private static void change(ProductStore store, SplittableRandom random) {
        long id = random.nextInt(60);
        if (random.nextInt(5) == 0) {
            store.delete(id);
        } else {
            store.upsert(Products.random(id, random));
        }
    }

    /** Several readers compare the cache with a fresh search while the relay applies changes and epochs start. */
    @Test
    void readersAndChangesAtTheSameTime() throws Exception {
        SplittableRandom random = new SplittableRandom(1);
        List<Query> queries = Queries.random(40, random);
        try (Directory index = FSDirectory.open(folder); Pipeline pipeline = pipeline(index, CrashPoints.NONE, UnaryOperator.identity())) {
            ProductStore store = pipeline.store();
            for (int i = 0; i < 100; i++) {
                change(store, random);
            }
            pipeline.startRelay(2);
            AtomicBoolean done = new AtomicBoolean(false);
            AtomicLong compared = new AtomicLong();
            ExecutorService threads = Executors.newFixedThreadPool(4);
            List<Future<List<String>>> readers = new ArrayList<>();
            for (int r = 0; r < 3; r++) {
                SplittableRandom own = random.split();
                readers.add(threads.submit(() -> {
                    List<String> wrong = new ArrayList<>();
                    while (!done.get()) {
                        Query q = queries.get(own.nextInt(queries.size()));
                        Pipeline.Compared c = pipeline.compare(q);
                        compared.incrementAndGet();
                        if (!c.same()) {
                            wrong.add(q.key() + ": cache " + c.cached() + ", fresh " + c.fresh());
                        }
                    }
                    return wrong;
                }));
            }
            SplittableRandom plain = random.split();
            Future<Long> searcher = threads.submit(() -> { // plain searches, without a check: they must not fail
                long count = 0;
                while (!done.get()) {
                    pipeline.search(queries.get(plain.nextInt(queries.size())));
                    count++;
                }
                return count;
            });
            for (int i = 0; i < 400; i++) {
                change(store, random);
            }
            waitUntilCaughtUp(pipeline);
            done.set(true);
            for (Future<List<String>> f : readers) {
                assertEquals(List.of(), f.get(60, TimeUnit.SECONDS));
            }
            assertTrue(searcher.get(60, TimeUnit.SECONDS) > 0);
            threads.shutdown();
            assertNull(pipeline.relayFailure());
            Pipeline.Stats stats = pipeline.stats();
            assertEquals(500, stats.appliedSeq());
            assertEquals(0, stats.lag());
            assertTrue(stats.epoch() > 5, "epochs of 40 changes");
            assertEquals(List.of(), Pipeline.differences(store.snapshot(), pipeline.indexContents()));
            System.out.println("readers and changes: " + compared.get() + " answers compared, all equal; " + stats);
        }
    }

    /** Brief, trap 3: a change must wait until a miss has stored its answer, so that it can delete the answer. */
    @Test
    void aChangeWaitsForAMissThatIsStoringItsAnswer() throws Exception {
        float[] east = {1, 0, 0, 0};
        Query red = new Query("red", Set.of("red"), east, Filter.ANY);
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean pauseOnce = new AtomicBoolean(false);
        CrashPoints pause = point -> {
            if (point.equals("search: a miss after its searches, before storing") && pauseOnce.getAndSet(false)) {
                paused.countDown();
                await(release);
            }
        };
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (Directory index = FSDirectory.open(folder); Pipeline pipeline = pipeline(index, pause, UnaryOperator.identity())) {
            ProductStore store = pipeline.store();
            store.upsert(new ShopProduct(1, "red shoe", east, 100, 1));
            pipeline.applyAvailable();
            pauseOnce.set(true);
            Future<List<Long>> miss = threads.submit(() -> pipeline.search(red));
            assertTrue(paused.await(10, TimeUnit.SECONDS));
            store.upsert(new ShopProduct(2, "red red boot", east, 100, 1)); // changes the answer
            Future<Integer> change = threads.submit(pipeline::applyAvailable);
            Thread.sleep(500);
            assertFalse(change.isDone(), "the change waits for the write lock");
            release.countDown();
            assertEquals(List.of(1L), miss.get(10, TimeUnit.SECONDS), "the answer before the change");
            assertEquals(1, change.get(10, TimeUnit.SECONDS));
            Pipeline.Compared now = pipeline.compare(red);
            assertTrue(now.same(), now.toString());
            assertTrue(now.cached().contains(2L));
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    void aChangeDeliveredTwiceOrAfterAGapIsNotAppliedAgain() throws IOException {
        SplittableRandom random = new SplittableRandom(3);
        List<Query> queries = Queries.random(20, random);
        try (Directory index = FSDirectory.open(folder); Pipeline pipeline = pipeline(index, CrashPoints.NONE, UnaryOperator.identity())) {
            ProductStore store = pipeline.store();
            for (int i = 0; i < 30; i++) {
                change(store, random);
            }
            List<OutboxRow> rows = store.after(0, 30);
            assertEquals(10, pipeline.apply(rows.subList(0, 10)));
            queries.forEach(pipeline::search);
            List<OutboxRow> gap = new ArrayList<>(rows.subList(10, 30));
            gap.remove(5); // change 16 is missing
            assertEquals(5, pipeline.apply(gap), "stops at the gap");
            assertEquals(15, pipeline.stats().appliedSeq());
            assertEquals(1, pipeline.stats().gapsWaited());
            assertEquals(15, pipeline.apply(rows), "every row again: the first 15 are ignored");
            assertEquals(15, pipeline.stats().duplicatesIgnored());
            assertEquals(0, pipeline.apply(rows));
            for (Query q : queries) {
                assertTrue(pipeline.compare(q).same(), q.key());
            }
            assertEquals(List.of(), Pipeline.differences(store.snapshot(), pipeline.indexContents()));
        }
    }

    @Test
    void aFailedScoringIsCountedAndTheRelayGoesOn() throws IOException {
        SplittableRandom random = new SplittableRandom(4);
        List<Query> queries = Queries.random(20, random);
        AtomicBoolean fail = new AtomicBoolean(false);
        UnaryOperator<Scoring> failing = scoring -> (kind, query, product) -> {
            if (fail.getAndSet(false)) {
                throw new IllegalStateException("scoring failed");
            }
            return scoring.score(kind, query, product);
        };
        try (Directory index = FSDirectory.open(folder); Pipeline pipeline = pipeline(index, CrashPoints.NONE, failing)) {
            ProductStore store = pipeline.store();
            for (int i = 0; i < 30; i++) {
                change(store, random);
            }
            while (pipeline.applyAvailable() > 0) {
            }
            queries.forEach(pipeline::search);
            fail.set(true);
            for (int i = 0; i < 10; i++) {
                change(store, random);
            }
            assertEquals(10, pipeline.applyAvailable());
            Pipeline.Stats stats = pipeline.stats();
            assertEquals(1, stats.scoringFailures());
            assertEquals(1, stats.cacheEmptied());
            assertEquals(40, stats.appliedSeq());
            for (Query q : queries) {
                assertTrue(pipeline.compare(q).same(), q.key());
            }
        }
    }

    /** After a restart the index opens at its commit; without a commit it is rebuilt from the database. */
    @Test
    void aRestartContinuesAndAMissingIndexIsRebuilt() throws IOException {
        SplittableRandom random = new SplittableRandom(5);
        List<Query> queries = Queries.random(20, random);
        Path second = folder.resolve("second");
        try (Directory index = FSDirectory.open(folder.resolve("first")); Directory other = FSDirectory.open(second)) {
            try (Pipeline pipeline = pipeline(index, CrashPoints.NONE, UnaryOperator.identity())) {
                for (int i = 0; i < 120; i++) {
                    change(pipeline.store(), random);
                }
                while (pipeline.applyAvailable() > 0) {
                }
                queries.forEach(pipeline::search);
            }
            ProductStore store = new ProductStore(db.dataSource(), Products.DIMENSIONS, CrashPoints.NONE);
            for (int i = 0; i < 30; i++) {
                change(store, random); // while the pipeline is down
            }
            for (Directory folderOfIndex : List.of(index, other)) {
                try (Pipeline pipeline = pipeline(folderOfIndex, CrashPoints.NONE, UnaryOperator.identity())) {
                    Pipeline.Stats stats = pipeline.stats();
                    assertEquals(150, stats.appliedSeq());
                    assertEquals(folderOfIndex == index ? 30 : 0, stats.applied(), "only the changes after the commit");
                    assertEquals(folderOfIndex == index ? 0 : 1, stats.rebuilds());
                    assertEquals(1, stats.epoch(), "a new epoch, with an empty cache");
                    assertEquals(List.of(), Pipeline.differences(store.snapshot(), pipeline.indexContents()));
                    for (Query q : queries) {
                        assertTrue(pipeline.compare(q).same(), q.key());
                    }
                }
            }
        }
    }

    static void waitUntilCaughtUp(Pipeline pipeline) throws InterruptedException {
        long until = System.nanoTime() + 120_000_000_000L;
        while (pipeline.stats().lag() > 0) {
            assertNull(pipeline.relayFailure());
            assertTrue(System.nanoTime() < until, "the relay did not catch up");
            Thread.sleep(5);
        }
    }

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
