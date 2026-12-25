package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.pipeline.OutboxRow;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Product changes through the API: they reach the database with their outbox row, then the index and the cache. */
class ChangeEndpointsTest {
    private static Running running;
    private static Http http;

    @BeforeAll
    static void start() {
        running = Running.start();
        http = running.http;
    }

    @AfterAll
    static void stop() {
        running.close();
    }

    private static Map<String, Object> ok(Http.Answer a) {
        assertEquals(200, a.status(), a.body());
        return JsonReader.object(a.body());
    }

    @SuppressWarnings("unchecked")
    private static List<Long> resultIds(Map<String, Object> search) {
        return ((List<Map<String, Object>>) search.get("results")).stream().map(p -> (Long) p.get("id")).toList();
    }

    private static Map<String, Object> search(String q, String filter) {
        return ok(http.get("/api/search?q=" + q.replace(" ", "+") + filter));
    }

    private static void assertFresh(String q, Filter filter, Map<String, Object> answer) {
        assertEquals(running.pipeline.compare(running.shop.query(q, filter)).fresh(), resultIds(answer), q);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> recent(long seq) {
        for (Map<String, Object> c : (List<Map<String, Object>>) ok(http.get("/api/changes/recent")).get("changes")) {
            if ((Long) c.get("seq") == seq) {
                return c;
            }
        }
        throw new AssertionError("change " + seq + " is not among the recent changes");
    }

    @Test
    void aDeleteReachesTheStoreTheIndexAndTheCache() throws InterruptedException {
        Map<String, Object> before = search("camping lantern", "");
        long top = resultIds(before).getFirst();
        assertEquals(true, search("camping lantern", "").get("fromCache"));

        long seq = (Long) ok(http.delete("/api/products/" + top)).get("seq");
        OutboxRow row = running.pipeline.store().after(seq - 1, 1).getFirst();
        assertEquals(seq, row.seq());
        assertEquals(top, row.productId());
        assertNull(row.after());
        assertNotNull(row.before());
        assertNull(running.pipeline.store().product(top));

        running.waitForNoLag();
        Map<String, Object> c = recent(seq);
        assertEquals("delete", c.get("kind"));
        assertTrue((Long) c.get("deletedFromCache") >= 1, c.toString());
        Map<String, Object> after = search("camping lantern", "");
        assertEquals(false, after.get("fromCache"));
        assertFalse(resultIds(after).contains(top));
        assertFresh("camping lantern", Filter.ANY, after);

        Http.Answer again = http.delete("/api/products/" + top);
        assertEquals(409, again.status());
        assertTrue(again.body().contains("no product with ID " + top), again.body());
    }

    @Test
    void aNewPriceMovesAProductOutOfABand() throws InterruptedException {
        String band = "&minPrice=0&maxPrice=50";
        Map<String, Object> before = search("coffee maker", band);
        long id = resultIds(before).getFirst();
        long seq = (Long) ok(http.post("/api/products/" + id + "/price", "price=99.99")).get("seq");
        assertEquals(9999, running.pipeline.store().product(id).priceCents());
        OutboxRow row = running.pipeline.store().after(seq - 1, 1).getFirst();
        assertEquals(9999, row.after().priceCents());
        assertEquals(row.before().text(), row.after().text()); // only the price changed

        running.waitForNoLag();
        assertEquals("update", recent(seq).get("kind"));
        Map<String, Object> after = search("coffee maker", band);
        assertFalse(resultIds(after).contains(id));
        assertFresh("coffee maker", new Filter(Filter.ANY_CATEGORY, 0, 5000), after);
    }

    @Test
    void aProductSetAsideCanBeAddedOnce() throws InterruptedException {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> offered = (List<Map<String, Object>>) ok(http.get("/api/products/set-aside")).get("products");
        assertFalse(offered.isEmpty());
        long id = (Long) offered.getFirst().get("id");
        long seq = (Long) ok(http.post("/api/products/add", "id=" + id)).get("seq");
        running.waitForNoLag();
        assertEquals("add", recent(seq).get("kind"));
        assertNotNull(running.pipeline.indexContents().get(id));

        Http.Answer again = http.post("/api/products/add", "id=" + id);
        assertEquals(409, again.status());
        assertTrue(again.body().contains("already in the store"), again.body());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> now = (List<Map<String, Object>>) ok(http.get("/api/products/set-aside")).get("products");
        assertTrue(now.stream().noneMatch(p -> (Long) p.get("id") == id));
    }

    private static void refused(Http.Answer a, int status, String message) {
        assertEquals(status, a.status(), a.body());
        assertTrue(((String) JsonReader.object(a.body()).get("error")).contains(message), a.body());
    }

    @Test
    void badChangesAreRefused() {
        long seq = running.pipeline.store().lastSeq();
        long some = running.shop.firstLoad().get(1).id();
        refused(http.post("/api/products/" + some + "/price", ""), 400, "the form field price is missing");
        refused(http.post("/api/products/" + some + "/price", "price=abc"), 400, "price must be a price in dollars");
        refused(http.post("/api/products/" + some + "/price", "price=-3"), 400, "price must be a price in dollars");
        refused(http.post("/api/products/987654/price", "price=3"), 409, "no product with ID 987654");
        refused(http.post("/api/products/x/price", "price=3"), 404, "no such path");
        refused(http.post("/api/products/1234567890123456789/price", "price=3"), 404, "no such path");
        refused(http.post("/api/products/add", "id=1"), 400, "is not one of the products set aside");
        refused(http.post("/api/products/add", "id=abc"), 400, "must be the ID of a product set aside");
        refused(http.post("/api/products/add", ""), 400, "must be the ID of a product set aside");
        refused(http.send("POST", "/api/products/add", Map.of("Origin", http.origin(), "Content-Type", "application/json"), "{\"id\":1}"),
                415, "must be application/x-www-form-urlencoded");
        refused(http.post("/api/products/add", "id=1&pad=" + "x".repeat(ApiServer.MAX_BODY_BYTES)), 413, "larger than");
        refused(http.send("PUT", "/api/products/" + some, Map.of("Origin", http.origin()), null), 405, "use DELETE");
        assertEquals(seq, running.pipeline.store().lastSeq()); // nothing was written
    }

    @Test
    void aChangeFromAnotherOriginIsRefused() {
        long seq = running.pipeline.store().lastSeq();
        long some = running.shop.firstLoad().get(2).id();
        int port = running.server.port();
        for (String origin : new String[] {"http://evil.example", "http://127.0.0.1:" + (port + 1), "https://127.0.0.1:" + port, "null",
                "http://127.0.0.1:" + port + ".evil.example"}) {
            Map<String, String> h = Map.of("Origin", origin, "Content-Type", "application/x-www-form-urlencoded");
            refused(http.send("POST", "/api/products/" + some + "/price", h, "price=1"), 403, "only from a page of this server");
            refused(http.send("DELETE", "/api/products/" + some, Map.of("Origin", origin), null), 403, "only from a page of this server");
            refused(http.send("POST", "/api/products/add", h, "id=" + running.shop.setAsideProducts().getLast().id()), 403,
                    "only from a page of this server");
        }
        // No Origin at all: a browser always sends one with POST and DELETE.
        refused(http.send("DELETE", "/api/products/" + some, Map.of(), null), 403, "only from a page of this server");
        refused(http.send("POST", "/api/products/" + some + "/price", Map.of("Content-Type", "application/x-www-form-urlencoded"), "price=1"),
                403, "only from a page of this server");
        // localhost is this server too.
        assertEquals(200, http.send("POST", "/api/products/" + some + "/price", Map.of("Origin", "http://localhost:" + port,
                "Content-Type", "application/x-www-form-urlencoded"), "price=12.34").status());
        assertEquals(seq + 1, running.pipeline.store().lastSeq()); // only the last change was written
    }

    @Test
    void aChangeWithAnotherHostIsRefused() {
        long seq = running.pipeline.store().lastSeq();
        long some = running.shop.firstLoad().get(3).id();
        Map<String, String> h = Map.of("Origin", http.origin(), "Content-Type", "application/x-www-form-urlencoded");
        for (String host : new String[] {"evil.example:" + running.server.port(), "127.0.0.1:1"}) {
            refused(http.send("POST", "/api/products/" + some + "/price", host, h, "price=1"), 403, "the Host header must be");
            refused(http.send("DELETE", "/api/products/" + some, host, Map.of("Origin", http.origin()), null), 403, "the Host header must be");
        }
        assertEquals(seq, running.pipeline.store().lastSeq());
    }

    @Test
    void readsNeedNoOrigin() {
        Map<String, String> h = Map.of("Origin", "http://evil.example");
        assertEquals(200, http.send("GET", "/api/metrics", h, null).status());
    }

    @Test
    void metricsShowTheLagAndTheCounts() throws InterruptedException {
        running.waitForNoLag();
        Map<String, Object> m = ok(http.get("/api/metrics"));
        assertEquals(0L, m.get("lag"));
        assertEquals(m.get("appliedSeq"), m.get("databaseSeq"));
        assertEquals(running.pipeline.store().lastSeq(), m.get("databaseSeq"));
        assertEquals(false, m.get("relayStopped"));
        assertEquals(running.pipeline.cacheStats().hits(), m.get("hits"));
        assertEquals(0L, m.get("cacheEmptiedBecauseScoringFailed"));
        assertTrue((Long) m.get("epoch") >= 1);
    }
}
