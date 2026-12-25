package hybridcache.server;

import hybridcache.pipeline.CrashPoints;
import hybridcache.pipeline.Pipeline;
import hybridcache.pipeline.ProductStore;
import org.apache.lucene.store.ByteBuffersDirectory;

/**
 * A database, a pipeline with the small catalogue, its relay, and the server on a free port. The products come in by the
 * first load, and the index is built from a snapshot, as at the demo's first start.
 */
final class Running implements AutoCloseable {
    final TestDatabase database;
    final Shop shop;
    final Pipeline pipeline;
    final ApiServer server;
    final Http http;

    private Running() {
        database = TestDatabase.start();
        shop = Shop.small();
        ProductStore.createTables(database.dataSource());
        try (ProductStore store = new ProductStore(database.dataSource(), shop.dimensions(), CrashPoints.NONE)) {
            store.loadInitial(shop.firstLoad()); // as the demo does at its first start (D18)
        }
        pipeline = Pipeline.start(database.dataSource(), new ByteBuffersDirectory(), shop.dimensions(), Pipeline.Settings.defaults());
        pipeline.startRelay(5);
        server = ApiServer.start(pipeline, shop, 0);
        http = new Http(server.port());
    }

    static Running start() {
        return new Running();
    }

    /** Waits until the relay has applied every change in the database. */
    void waitForNoLag() throws InterruptedException {
        long end = System.nanoTime() + 30_000_000_000L;
        while (pipeline.stats().lag() > 0) {
            if (System.nanoTime() > end) {
                throw new AssertionError("the relay did not catch up: " + pipeline.stats() + ", " + pipeline.relayFailure());
            }
            Thread.sleep(5);
        }
    }

    @Override
    public void close() {
        server.close();
        pipeline.close();
        database.close();
    }
}
