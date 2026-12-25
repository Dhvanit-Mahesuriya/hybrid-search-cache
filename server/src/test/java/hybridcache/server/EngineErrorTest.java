package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** When the database is gone, requests get a 500 with the reason, they are counted, and the server goes on. */
class EngineErrorTest {
    @Test
    void theServerGoesOnAfterAnErrorInTheEngine() {
        Running running = Running.start();
        try {
            assertEquals(200, running.http.get("/api/metrics").status());
            running.database.close(); // the store's connections fail from now on
            Http.Answer a = running.http.get("/api/metrics");
            assertEquals(500, a.status(), a.body());
            assertTrue(a.body().contains("error in the server"), a.body());
            Http.Answer change = running.http.delete("/api/products/" + running.shop.firstLoad().getFirst().id());
            assertEquals(500, change.status(), change.body());
            assertEquals(404, running.http.get("/api/nothing").status()); // still answering
        } finally {
            running.server.close();
            running.pipeline.close(); // needs no database: it commits the index and closes the kept connections
        }
    }
}
