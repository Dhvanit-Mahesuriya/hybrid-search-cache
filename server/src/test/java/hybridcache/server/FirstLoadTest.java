package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.pipeline.CrashPoints;
import hybridcache.pipeline.Pipeline;
import hybridcache.pipeline.ProductStore;
import hybridcache.search.ShopProduct;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The first load writes no outbox rows: it is allowed only into an empty store at change 0 (D18). */
class FirstLoadTest {
    private static TestDatabase database;
    private static final Shop SHOP = Shop.small();

    @BeforeAll
    static void start() {
        database = TestDatabase.start();
    }

    @AfterAll
    static void stop() {
        database.close();
    }

    @BeforeEach
    void emptySchema() throws SQLException {
        try (Connection c = database.dataSource().getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA public CASCADE");
            s.execute("CREATE SCHEMA public");
        }
        ProductStore.createTables(database.dataSource());
    }

    private static ProductStore store() {
        return new ProductStore(database.dataSource(), SHOP.dimensions(), CrashPoints.NONE);
    }

    @Test
    void theFirstLoadWritesProductsAtChangeZeroAndNoOutboxRows() {
        try (ProductStore store = store()) {
            assertTrue(store.isEmpty());
            store.loadInitial(SHOP.firstLoad());
            assertFalse(store.isEmpty());
            assertEquals(0, store.lastSeq());
            assertTrue(store.after(0, 10).isEmpty());
            assertEquals(SHOP.firstLoad().size(), store.snapshot().products().size());
        }
        // The pipeline builds the index from the snapshot and has every product.
        try (Pipeline p = Pipeline.start(database.dataSource(), new ByteBuffersDirectory(), SHOP.dimensions(), Pipeline.Settings.defaults())) {
            assertEquals(SHOP.firstLoad().size(), p.indexContents().size());
            assertEquals(1, p.stats().rebuilds());
        }
    }

    @Test
    void aSecondLoadIsRefused() {
        try (ProductStore store = store()) {
            store.loadInitial(SHOP.firstLoad());
            ProductStore.Refused e = assertThrows(ProductStore.Refused.class, () -> store.loadInitial(SHOP.firstLoad()));
            assertTrue(e.getMessage().contains("needs an empty store"), e.getMessage());
            assertEquals(SHOP.firstLoad().size(), store.snapshot().products().size());
        }
    }

    @Test
    void aLoadAfterAChangeIsRefused() {
        try (ProductStore store = store()) {
            ShopProduct one = SHOP.firstLoad().getFirst();
            long seq = store.upsert(one);
            store.deleteExisting(one.id()); // empty again, but at change 2
            assertTrue(store.isEmpty());
            ProductStore.Refused e = assertThrows(ProductStore.Refused.class, () -> store.loadInitial(SHOP.firstLoad()));
            assertTrue(e.getMessage().contains("needs a store at change 0, not at change " + (seq + 1)), e.getMessage());
            assertTrue(store.isEmpty());
        }
    }

    @Test
    void aLoadWithAnotherVectorLengthWritesNothing() {
        try (ProductStore store = store()) {
            List<ShopProduct> wrong = List.of(new ShopProduct(1, "a", new float[] {1, 0}, 100, 0));
            assertThrows(IllegalArgumentException.class, () -> store.loadInitial(wrong));
            assertTrue(store.isEmpty());
        }
    }
}
