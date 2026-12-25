package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.pipeline.Pipeline;
import java.net.InetAddress;
import java.util.Map;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The parts of the server that every endpoint shares: addresses, headers, errors. */
class ApiServerTest {
    private static TestDatabase database;
    private static Pipeline pipeline;
    private static ApiServer server;
    private static Http http;

    @BeforeAll
    static void start() {
        database = TestDatabase.start();
        pipeline = Pipeline.start(database.dataSource(), new ByteBuffersDirectory(), 4, Pipeline.Settings.defaults());
        server = ApiServer.start(pipeline, 0);
        http = new Http(server.port());
    }

    @AfterAll
    static void stop() {
        server.close();
        pipeline.close();
        database.close();
    }

    @Test
    void listensOnlyOnTheLoopbackAddress() {
        assertEquals(InetAddress.getLoopbackAddress(), server.address().getAddress());
    }

    @Test
    void metricsAreJson() {
        Http.Answer a = http.get("/api/metrics");
        assertEquals(200, a.status());
        assertEquals("application/json; charset=utf-8", a.headers().get("content-type"));
        assertEquals("no-store", a.headers().get("cache-control"));
        assertEquals("nosniff", a.headers().get("x-content-type-options"));
        for (String field : new String[] {"hits", "misses", "lag", "appliedSeq", "databaseSeq", "epoch",
                "cacheEmptiedBecauseScoringFailed", "scoringFailures", "relayStopped"}) {
            assertTrue(a.body().contains("\"" + field + "\":"), field + " in " + a.body());
        }
    }

    @Test
    void localhostIsAcceptedAsHost() {
        assertEquals(200, http.send("GET", "/api/metrics", "localhost:" + server.port(), Map.of(), null).status());
        assertEquals(200, http.send("GET", "/api/metrics", "LOCALHOST:" + server.port(), Map.of(), null).status());
    }

    @Test
    void anotherHostIsRefused() {
        for (String host : new String[] {"evil.example:" + server.port(), "127.0.0.1", "localhost:1", "127.0.0.1:" + server.port() + ".evil.example"}) {
            Http.Answer a = http.send("GET", "/api/metrics", host, Map.of(), null);
            assertEquals(403, a.status(), host);
            assertTrue(a.body().contains("the Host header must be 127.0.0.1:" + server.port()), a.body());
        }
    }

    @Test
    void aMissingHostIsRefused() {
        // HTTP/1.1 requires Host, so the JDK's server already refuses it with 400, before our check.
        assertEquals(400, http.send("GET", "/api/metrics", null, Map.of(), null).status());
        assertEquals(403, http.send("GET", "/api/metrics", "", Map.of(), null).status());
    }

    @Test
    void anUnknownPathIs404() {
        Http.Answer a = http.get("/api/nothing");
        assertEquals(404, a.status());
        assertEquals("{\"error\":\"no such path: /api/nothing\"}", a.body());
    }

    @Test
    void aWrongMethodIs405WithAllow() {
        Http.Answer a = http.post("/api/metrics", "");
        assertEquals(405, a.status());
        assertEquals("GET", a.headers().get("allow"));
        assertTrue(a.body().contains("POST is not allowed on /api/metrics"), a.body());
    }

    @Test
    void parametersAreDecodedAndRefusedWhenUnclear() {
        assertEquals(Map.of("q", "red shoe", "a", "ü&"), ApiServer.parse("q=red+shoe&a=%C3%BC%26"));
        assertEquals(400, assertRefused(() -> ApiServer.parse("q=1&q=2")));
        assertEquals(400, assertRefused(() -> ApiServer.parse("q=%zz")));
    }

    @Test
    void theServerGoesOnAfterRefusedRequests() {
        for (int i = 0; i < 20; i++) {
            http.send("GET", "/api/metrics", "bad:1", Map.of(), null);
            http.get("/api/metrics?x=%zz");
        }
        Http.Answer a = http.get("/api/metrics");
        assertEquals(200, a.status());
        assertTrue(a.body().contains("\"serverErrors\":0"), a.body());
    }

    private static int assertRefused(Runnable r) {
        try {
            r.run();
        } catch (ApiException e) {
            return e.status();
        }
        throw new AssertionError("not refused");
    }
}
