package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import hybridcache.pipeline.CrashPoints;
import hybridcache.pipeline.Pipeline;
import hybridcache.pipeline.ProductStore;
import hybridcache.search.ShopProduct;
import java.util.Map;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/** Without a relay, changes wait in the outbox: the metrics show them as lag until they are applied. */
class MetricsLagTest {
    @Test
    void lagIsTheChangesInTheDatabaseThatTheIndexDoesNotHaveYet() {
        Shop shop = Shop.small();
        try (TestDatabase database = TestDatabase.start()) {
            ProductStore.createTables(database.dataSource());
            try (ProductStore store = new ProductStore(database.dataSource(), shop.dimensions(), CrashPoints.NONE)) {
                store.loadInitial(shop.firstLoad());
            }
            try (Pipeline pipeline = Pipeline.start(database.dataSource(), new ByteBuffersDirectory(), shop.dimensions(),
                    Pipeline.Settings.defaults());
                 ApiServer server = ApiServer.start(pipeline, shop, 0)) {
                Http http = new Http(server.port());
                ShopProduct p = shop.firstLoad().getFirst();
                for (int i = 1; i <= 3; i++) {
                    assertEquals(200, http.post("/api/products/" + p.id() + "/price", "price=" + i).status());
                }
                Map<String, Object> m = JsonReader.object(http.get("/api/metrics").body());
                assertEquals(3L, m.get("lag"));
                assertEquals(3L, m.get("databaseSeq"));
                assertEquals(0L, m.get("appliedSeq"));
                pipeline.applyAvailable();
                m = JsonReader.object(http.get("/api/metrics").body());
                assertEquals(0L, m.get("lag"));
                assertEquals(3L, m.get("appliedSeq"));
            }
        }
    }
}
