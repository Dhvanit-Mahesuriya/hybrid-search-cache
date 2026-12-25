package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.pipeline.CrashPoints.SimulatedCrash;
import hybridcache.search.ShopProduct;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProductStoreTest {
    private static TestDatabase db;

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

    private ProductStore store(CrashPoints crash) {
        return new ProductStore(db.dataSource(), Products.DIMENSIONS, crash);
    }

    @Test
    void eachChangeGetsTheNextNumberAndBothVersions() {
        ProductStore store = store(CrashPoints.NONE);
        SplittableRandom random = new SplittableRandom(1);
        ShopProduct a = Products.random(7, random);
        ShopProduct b = Products.random(7, random);
        assertEquals(1, store.upsert(a));
        assertEquals(2, store.upsert(b));
        assertEquals(3, store.delete(7));
        assertEquals(4, store.delete(7)); // nothing to delete, but still a change
        List<OutboxRow> rows = store.after(0, 10);
        assertEquals(List.of(1L, 2L, 3L, 4L), rows.stream().map(OutboxRow::seq).toList());
        Products.assertSame(null, rows.get(0).before());
        Products.assertSame(a, rows.get(0).after());
        Products.assertSame(a, rows.get(1).before());
        Products.assertSame(b, rows.get(1).after());
        Products.assertSame(b, rows.get(2).before());
        Products.assertSame(null, rows.get(2).after());
        Products.assertSame(null, rows.get(3).before());
        assertNull(store.product(7));
        assertEquals(4, store.lastSeq());
        assertEquals(List.of(3L, 4L), store.after(2, 10).stream().map(OutboxRow::seq).toList());
        assertEquals(List.of(1L), store.after(0, 1).stream().map(OutboxRow::seq).toList());
    }

    /** A change committed while a snapshot is read belongs to neither half of it: the products match the number. */
    @Test
    void aSnapshotIsOneMoment() {
        SplittableRandom random = new SplittableRandom(6);
        ProductStore writer = store(CrashPoints.NONE);
        for (int i = 0; i < 5; i++) {
            writer.upsert(Products.random(i, random));
        }
        ShopProduct late = Products.random(2, random);
        CrashPoints between = point -> {
            if (point.equals("store: snapshot between the number and the products")) {
                writer.upsert(late); // another connection, committed before the products are read
                writer.upsert(Products.random(9, random));
            }
        };
        ProductStore.Snapshot snapshot = store(between).snapshot();
        assertEquals(5, snapshot.seq());
        assertEquals(5, snapshot.products().size());
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L), snapshot.lastSeqs());
        assertEquals(7, writer.lastSeq());
    }

    @Test
    void aVectorOfAnotherLengthIsRefused() {
        ProductStore store = store(CrashPoints.NONE);
        assertThrows(IllegalArgumentException.class, () -> store.upsert(new ShopProduct(1, "red", new float[] {1, 0}, 1, 1)));
        assertEquals(0, store.lastSeq());
    }

    /** A crash before the commit leaves nothing behind, not even a used number. A crash after it keeps everything. */
    @Test
    void aCrashBeforeTheCommitWritesNothing() {
        SplittableRandom random = new SplittableRandom(2);
        ShopProduct first = Products.random(1, random);
        store(CrashPoints.NONE).upsert(first);
        List<String> points = List.of("store: before the counter", "store: before the product row", "store: before the outbox row",
                "store: before the commit");
        for (String point : points) {
            ProductStore store = store(p -> {
                if (p.equals(point)) {
                    throw new SimulatedCrash(p);
                }
            });
            assertThrows(SimulatedCrash.class, () -> store.upsert(Products.random(1, random)), point);
            assertThrows(SimulatedCrash.class, () -> store.delete(1), point);
            assertEquals(1, store.lastSeq(), point);
            Products.assertSame(first, store.product(1));
            assertEquals(1, store.after(0, 10).size(), point);
        }
        ProductStore store = store(p -> {
            if (p.equals("store: after the commit")) {
                throw new SimulatedCrash(p);
            }
        });
        assertThrows(SimulatedCrash.class, () -> store.delete(1));
        assertEquals(2, store.lastSeq());
        assertNull(store.product(1));
        assertEquals(2, store(CrashPoints.NONE).upsert(Products.random(5, random)) - 1, "the next number follows without a gap");
    }

    /** Brief, trap 4: a change that commits late must not be skipped. The next writer waits for it. */
    @Test
    void aLateCommitHoldsBackTheNextChange() throws Exception {
        SplittableRandom random = new SplittableRandom(3);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        ProductStore slow = store(p -> {
            if (p.equals("store: before the commit") && first.getAndSet(false)) {
                holding.countDown();
                await(release);
            }
        });
        ProductStore store = store(CrashPoints.NONE);
        store.upsert(Products.random(1, random));
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<Long> late = threads.submit(() -> slow.upsert(Products.random(2, random)));
            assertTrue(holding.await(10, TimeUnit.SECONDS));
            Future<Long> next = threads.submit(() -> store.upsert(Products.random(3, random)));
            Thread.sleep(1_000);
            assertFalse(next.isDone(), "the next change waits for the counter row");
            assertEquals(List.of(1L), store.after(0, 10).stream().map(OutboxRow::seq).toList(), "nothing after 1 is visible yet");
            release.countDown();
            assertEquals(2, late.get(10, TimeUnit.SECONDS));
            assertEquals(3, next.get(10, TimeUnit.SECONDS));
            assertEquals(List.of(1L, 2L, 3L), store.after(0, 10).stream().map(OutboxRow::seq).toList());
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }

    /**
     * Several writers at once, and a reader that polls all the time. The reader must see the numbers without a gap, and each
     * old version must be the new version of the change before it for the same product.
     */
    @Test
    void parallelWritersGiveAnOrderedOutboxWithExactOldVersions() throws Exception {
        ProductStore store = store(CrashPoints.NONE);
        int writers = 4;
        int changesEach = 150;
        ExecutorService threads = Executors.newFixedThreadPool(writers + 1);
        AtomicBoolean done = new AtomicBoolean(false);
        try {
            Future<List<Long>> reader = threads.submit(() -> {
                List<Long> seen = new ArrayList<>();
                long last = 0;
                while (!done.get() || last < store.lastSeq()) {
                    for (OutboxRow row : store.after(last, 50)) {
                        seen.add(row.seq());
                        last = row.seq();
                    }
                }
                return seen;
            });
            List<Future<?>> work = new ArrayList<>();
            for (int w = 0; w < writers; w++) {
                SplittableRandom random = new SplittableRandom(100 + w);
                work.add(threads.submit(() -> {
                    for (int i = 0; i < changesEach; i++) {
                        long id = random.nextInt(20); // shared IDs: writers change the same products
                        if (random.nextInt(4) == 0) {
                            store.delete(id);
                        } else {
                            store.upsert(Products.random(id, random));
                        }
                    }
                }));
            }
            for (Future<?> f : work) {
                f.get(120, TimeUnit.SECONDS);
            }
            done.set(true);
            List<Long> seen = reader.get(60, TimeUnit.SECONDS);
            int total = writers * changesEach;
            for (int i = 0; i < seen.size(); i++) {
                assertEquals(i + 1, seen.get(i), "the reader saw a gap or a wrong order");
            }
            assertEquals(total, seen.size());
            Map<Long, ShopProduct> replayed = new HashMap<>();
            for (OutboxRow row : store.after(0, total)) {
                Products.assertSame(replayed.get(row.productId()), row.before());
                if (row.after() == null) {
                    replayed.remove(row.productId());
                } else {
                    replayed.put(row.productId(), row.after());
                }
            }
            ProductStore.Snapshot now = store.snapshot();
            assertEquals(total, now.seq());
            assertEquals(replayed.size(), now.products().size());
            for (ShopProduct p : now.products()) {
                Products.assertSame(replayed.get(p.id()), p);
            }
            System.out.println("parallel writers: " + total + " changes, the reader saw them in order without a gap");
        } finally {
            done.set(true);
            threads.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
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
