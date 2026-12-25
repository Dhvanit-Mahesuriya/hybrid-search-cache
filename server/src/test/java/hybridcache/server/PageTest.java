package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The Rank Lab's three files: served with a strict content policy, loading nothing from other sites. */
class PageTest {
    private static Running running;

    @BeforeAll
    static void start() {
        running = Running.start();
    }

    @AfterAll
    static void stop() {
        running.close();
    }

    @Test
    void theThreeFilesAreServedWithTheirTypes() {
        String[][] files = {{"/", "text/html"}, {"/rank-lab.js", "text/javascript"}, {"/rank-lab.css", "text/css"}};
        for (String[] f : files) {
            Http.Answer a = running.http.get(f[0]);
            assertEquals(200, a.status(), f[0]);
            assertTrue(a.headers().get("content-type").startsWith(f[1]), a.headers().toString());
            assertEquals("default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
                    a.headers().get("content-security-policy"));
            assertFalse(a.body().contains("http://") || a.body().contains("https://"), f[0] + " names another site");
        }
    }

    @Test
    void thePageHasNoInlineScriptAndTheScriptWritesNoHtml() {
        String html = running.http.get("/").body();
        assertTrue(html.contains("<script src=\"/rank-lab.js\" defer></script>"));
        assertEquals(1, html.split("<script").length - 1, "one script tag, with no inline code");
        assertFalse(html.contains(" style=") || html.contains(" onclick="), "inline styles or handlers break the policy");
        String js = running.http.get("/rank-lab.js").body();
        assertFalse(js.contains("innerHTML") || js.contains("outerHTML") || js.contains("insertAdjacentHTML") || js.contains("eval("),
                "text from the server must be set with textContent");
    }

    @Test
    void otherPathsAreNotFiles() {
        assertEquals(404, running.http.get("/index.html").status());
        assertEquals(404, running.http.get("/../build.gradle.kts").status());
        assertEquals(405, running.http.post("/", "").status());
    }
}
