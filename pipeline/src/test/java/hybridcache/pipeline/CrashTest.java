package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Query;
import hybridcache.pipeline.CrashPoints.SimulatedCrash;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.io.TempDir;

/**
 * Crashes forced at fixed points (D17). After a crash, everything in memory is thrown away: the index writer is rolled back
 * to its last commit on disk, and the database connections are closed. Then a new pipeline starts on the same database and
 * folder. After every restart: the index equals the database, and every answer of the cache equals a fresh search.
 *
 * <p>Each scenario: start on an empty folder, 15 changes, an unforced crash, restart, 10 changes, a normal stop, then a
 * start on a second, empty folder (a rebuild with data), 5 changes. One forced crash fires somewhere in it. More seeds:
 * -Dcrash.seeds=6.
 */
class CrashTest {
    private static final int SEEDS = Integer.getInteger("crash.seeds", 2);
    private static TestDatabase db;
    private static final StringBuilder REPORT = new StringBuilder();
    @TempDir
    Path folder;

    @BeforeAll
    static void start() {
        db = TestDatabase.start();
    }

    @AfterAll
    static void stop() {
        db.close();
        System.out.print("CRASH REPORT, " + SEEDS + " seeds\n" + REPORT);
    }

    static Stream<String> points() {
        return Stream.of("store: before the counter", "store: before the product row", "store: before the outbox row",
                "store: before the commit", "store: after the commit", "relay: after reading a batch",
                "relay: after the index change, before the cache", "relay: after the cache", "relay: before the index commit",
                "relay: after the index commit", "search: a miss after its searches, before storing",
                "start: after the rebuild, before its commit", "start: before the first epoch",
                "store: snapshot between the number and the products");
    }

    /** Fires once, at the n-th time the point is reached. */
    private static final class Armed implements CrashPoints {
        private final String point;
        private final int at;
        private int seen;
        private boolean fired;
        /** True while a check runs: the checks must not crash. */
        private boolean quiet;

        Armed(String point, int at) {
            this.point = point;
            this.at = at;
        }

        @Override
        public synchronized void reached(String p) {
            if (!fired && !quiet && p.equals(point) && ++seen == at) {
                fired = true;
                throw new SimulatedCrash(p);
            }
        }
    }

    /** What one scenario saw. */
    private static final class Counts {
        int forced;
        int restarts;
        long replayed;
        int checks;
        long compared;
    }

    @ParameterizedTest
    @MethodSource("points")
    void everyRestartRecoversToCorrectResults(String point) throws IOException {
        Counts total = new Counts();
        // The points of a start, a rebuild or a miss are reached only a few times in a scenario.
        int[] counts = point.startsWith("start") || point.contains("snapshot") || point.startsWith("search") ? new int[] {1, 2} : new int[] {1, 4};
        for (int seed = 1; seed <= SEEDS; seed++) {
            for (int at : counts) {
                Products.emptySchema(db.dataSource());
                Armed armed = new Armed(point, at);
                Counts c = scenario(armed, new SplittableRandom(seed * 1_000L + at), folder.resolve(seed + "-" + at));
                assertTrue(armed.fired, "the crash at " + point + " did not fire, count " + at);
                total.forced += c.forced;
                total.restarts += c.restarts;
                total.replayed += c.replayed;
                total.checks += c.checks;
                total.compared += c.compared;
            }
        }
        String line = "%-55s forced crashes %3d, restarts %3d, changes applied again %4d, checks %3d, answers compared %5d%n"
                .formatted(point, total.forced, total.restarts, total.replayed, total.checks, total.compared);
        synchronized (REPORT) {
            REPORT.append(line);
        }
        System.out.print(line);
    }

    private Counts scenario(Armed armed, SplittableRandom random, Path base) throws IOException {
        Counts counts = new Counts();
        List<Query> queries = Queries.random(12, random);
        try (Directory first = FSDirectory.open(base.resolve("first")); Directory second = FSDirectory.open(base.resolve("second"))) {
            Life life = new Life(armed, first, counts, queries);
            life.work(15, random);
            life.restart(true); // an unforced crash: whatever was not committed is lost
            life.work(10, random);
            life.pipeline.close();
            Life rebuilt = new Life(armed, second, counts, queries); // no commit in this folder: rebuilt from the database
            rebuilt.work(5, random);
            rebuilt.pipeline.close();
        }
        return counts;
    }

    /** One pipeline on one folder, restarted after every crash. */
    private static final class Life {
        private final Armed armed;
        private final Directory index;
        private final Counts counts;
        private final List<Query> queries;
        Pipeline pipeline;

        Life(Armed armed, Directory index, Counts counts, List<Query> queries) {
            this.armed = armed;
            this.index = index;
            this.counts = counts;
            this.queries = queries;
            pipeline = startAfterCrashes();
            check();
        }

        private Pipeline startAfterCrashes() {
            while (true) {
                try {
                    Pipeline p = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL, armed,
                            UnaryOperator.identity());
                    counts.replayed += p.stats().applied();
                    return p;
                } catch (SimulatedCrash e) {
                    counts.forced++; // the start itself cleans up what it opened
                }
            }
        }

        void restart(boolean crash) {
            if (crash) {
                pipeline.crash();
            }
            counts.restarts++;
            pipeline = startAfterCrashes();
            check();
        }

        void work(int changes, SplittableRandom random) {
            for (int i = 1; i <= changes; i++) {
                long before = pipeline.store().lastSeq();
                try {
                    long id = random.nextInt(25);
                    if (random.nextInt(5) == 0) {
                        pipeline.store().delete(id);
                    } else {
                        pipeline.store().upsert(Products.random(id, random));
                    }
                } catch (SimulatedCrash e) {
                    counts.forced++;
                    long after = new ProductStore(db.dataSource(), Products.DIMENSIONS, CrashPoints.NONE).lastSeq();
                    assertEquals(e.getMessage().endsWith("after the commit") ? before + 1 : before, after,
                            "a change counts only if it was committed: " + e.getMessage());
                    restart(true);
                }
                if (i % 4 == 0) {
                    act(() -> pipeline.applyAvailable());
                }
                if (i % 3 == 0) {
                    Query q = queries.get(random.nextInt(queries.size()));
                    act(() -> pipeline.search(q));
                }
            }
            act(() -> {
                while (pipeline.applyAvailable() > 0) {
                }
            });
            check();
        }

        private void act(Runnable action) {
            try {
                action.run();
            } catch (SimulatedCrash e) {
                counts.forced++;
                restart(true);
            }
        }

        /** The index equals the database, nothing is waiting, and every cached answer equals a fresh search. */
        private void check() {
            synchronized (armed) {
                armed.quiet = true;
            }
            try {
                checkQuietly();
            } finally {
                synchronized (armed) {
                    armed.quiet = false;
                }
            }
        }

        private void checkQuietly() {
            Pipeline.Stats stats = pipeline.stats();
            assertEquals(stats.databaseSeq(), stats.appliedSeq(), "caught up");
            assertEquals(List.of(), Pipeline.differences(pipeline.store().snapshot(), pipeline.indexContents()));
            for (int round = 0; round < 2; round++) { // the second round reads from the cache
                for (Query q : queries) {
                    Pipeline.Compared c = pipeline.compare(q);
                    assertTrue(c.same(), q.key() + ": " + c);
                    counts.compared++;
                }
            }
            counts.checks++;
        }
    }
}
