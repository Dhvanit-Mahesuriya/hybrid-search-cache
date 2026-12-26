package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** D20, section 2: the TTL panel in explain shows a stale answer after a change, and never reaches the exact path. */
class TtlPanelEndpointTest {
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
    private static Map<String, Object> ttl(Map<String, Object> explain) {
        return (Map<String, Object>) explain.get("ttl");
    }

    @SuppressWarnings("unchecked")
    private static List<Long> ids(Map<String, Object> withResults) {
        return ((List<Map<String, Object>>) withResults.get("results")).stream().map(p -> (Long) p.get("id")).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Long> fresh(Map<String, Object> explain) {
        return (List<Long>) explain.get("fresh");
    }

    @Test
    void afterAPriceChangeTheTtlAnswerIsMarkedStaleAndTheExactOneIsFresh() throws InterruptedException {
        String path = "/api/explain?q=coffee+maker&minPrice=0&maxPrice=50";
        Map<String, Object> first = ok(http.get(path));
        Map<String, Object> t1 = ttl(first);
        assertEquals(10_000L, t1.get("ttlRequests"));
        assertEquals(false, t1.get("fromTtlCache"));
        assertEquals(false, t1.get("stale"));
        assertEquals(fresh(first), ids(t1));
        long staleBefore = (Long) t1.get("staleAnswers");

        long id = fresh(first).getFirst();
        ok(http.post("/api/products/" + id + "/price", "price=99.99")); // out of the band
        running.waitForNoLag();

        Map<String, Object> after = ok(http.get(path));
        Map<String, Object> t2 = ttl(after);
        assertEquals(true, t2.get("fromTtlCache"));
        assertEquals(true, t2.get("stale"));
        assertTrue((Long) t2.get("age") >= 1, t2.toString());
        assertEquals(ids(t1), ids(t2)); // the old answer, as a TTL cache would give it
        assertTrue(ids(t2).contains(id));
        assertEquals(staleBefore + 1, (Long) t2.get("staleAnswers"));
        @SuppressWarnings("unchecked")
        Map<String, Object> moved = ((List<Map<String, Object>>) t2.get("results")).stream()
                .filter(p -> (Long) p.get("id") == id).findFirst().orElseThrow();
        assertEquals(false, moved.get("inFresh"));
        assertEquals(9999L, moved.get("priceCents")); // its price now, read from the store

        // The exact path is untouched by the TTL panel.
        assertEquals(true, after.get("same"));
        assertFalse(fresh(after).contains(id));
        assertEquals(running.pipeline.compare(running.shop.query("coffee maker", new Filter(Filter.ANY_CATEGORY, 0, 5000))).fresh(),
                fresh(after));
        Map<String, Object> search = ok(http.get("/api/search?q=coffee+maker&minPrice=0&maxPrice=50"));
        assertEquals(fresh(after), ids(search));
        assertNotEquals(ids(t2), ids(search));
        assertFalse(search.containsKey("ttl"));
    }

    @Test
    void theTtlPanelDoesNotChangeTheCountsOfThePipelineCache() {
        String path = "/api/explain?q=camping+lantern";
        ok(http.get(path));
        Map<String, Object> m1 = ok(http.get("/api/metrics"));
        Map<String, Object> e = ok(http.get(path)); // a TTL hit and a pipeline hit
        Map<String, Object> m2 = ok(http.get("/api/metrics"));
        assertEquals(true, ttl(e).get("fromTtlCache"));
        assertEquals(true, e.get("fromCache"));
        assertEquals((Long) m1.get("hits") + 1, (Long) m2.get("hits"));
        assertEquals(m1.get("misses"), m2.get("misses"));
    }
}
