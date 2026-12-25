package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * A client that sends half a request is cut off after the time limit, so stalled connections do not pile up. Found by
 * the attack at the end of M5; the tests in AttackTest check that such clients do not stop the answers to others.
 */
class StalledRequestTest {
    @Test
    void aRequestThatIsNeverFinishedIsClosedAfterTheTimeLimit() throws Exception {
        try (Running running = Running.start();
             Socket s = new Socket(InetAddress.getLoopbackAddress(), running.server.port())) {
            s.setSoTimeout((ApiServer.MAX_REQUEST_SECONDS + 10) * 1000);
            s.getOutputStream().write(("GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + running.server.port() + "\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            long start = System.nanoTime();
            int read;
            try {
                read = s.getInputStream().read();
            } catch (java.net.SocketException reset) {
                read = -1; // closed by the server
            }
            long seconds = (System.nanoTime() - start) / 1_000_000_000L;
            assertEquals(-1, read, "the server answered a request that was never finished");
            assertTrue(seconds >= ApiServer.MAX_REQUEST_SECONDS - 1 && seconds <= ApiServer.MAX_REQUEST_SECONDS + 3,
                    "closed after " + seconds + " s");
            assertEquals(200, running.http.get("/api/metrics").status());
        }
    }
}
