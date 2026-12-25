package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import hybridcache.pipeline.ProductStore;
import hybridcache.search.ShopProduct;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Attacks on the claims of the M5 server, written by the separate agent of the attack at the end of M5 (part 7). Each
 * test fails if the claim it names is broken. Kept as found, except the test of malformed requests: see there.
 */
class AttackTest {

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Sends raw bytes and reads all the answer (Connection: close assumed), with a timeout. Returns null on timeout. */
    private static String raw(int port, String request, int timeoutMillis) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            s.setSoTimeout(timeoutMillis);
            s.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try {
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                }
            } catch (SocketTimeoutException e) {
                return out.size() == 0 ? null : out.toString(StandardCharsets.UTF_8);
            } catch (IOException e) {
                return out.size() == 0 ? "(connection reset: " + e + ")" : out.toString(StandardCharsets.UTF_8);
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    // ---- Claim 6: nothing makes the server stop answering ----

    /** Four clients that send only part of their headers take every one of the 4 threads; then nobody gets an answer. */
    @Test
    void claim6_fourSlowHeaderClientsStopTheServer() throws Exception {
        try (Running running = Running.start()) {
            int port = running.server.port();
            List<Socket> slow = new ArrayList<>();
            try {
                for (int i = 0; i < 4; i++) {
                    Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
                    s.getOutputStream().write(("GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                    slow.add(s);
                }
                Thread.sleep(500);
                long t = System.nanoTime();
                String answer = raw(port, "GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n", 10_000);
                assertTrue(answer != null && answer.startsWith("HTTP/1.1 200"),
                        "with 4 slow clients, a normal request got no answer in " + (System.nanoTime() - t) / 1_000_000 + " ms: " + answer);
            } finally {
                for (Socket s : slow) {
                    s.close();
                }
            }
        }
    }

    /** Four GET requests that announce a body and never send it: the server waits for the body in each of its 4 threads. */
    @Test
    void claim6_fourGetsWithAnUnsentBodyStopTheServer() throws Exception {
        try (Running running = Running.start()) {
            int port = running.server.port();
            List<Socket> slow = new ArrayList<>();
            try {
                for (int i = 0; i < 4; i++) {
                    Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
                    s.getOutputStream().write(("GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + port
                            + "\r\nContent-Length: 100\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                    slow.add(s);
                }
                Thread.sleep(500);
                long t = System.nanoTime();
                String answer = raw(port, "GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n", 10_000);
                assertTrue(answer != null && answer.startsWith("HTTP/1.1 200"),
                        "with 4 unsent bodies, a normal request got no answer in " + (System.nanoTime() - t) / 1_000_000 + " ms: " + answer);
            } finally {
                for (Socket s : slow) {
                    s.close();
                }
            }
        }
    }

    // ---- Claim 6: malformed HTTP is refused, and the server goes on ----

    /**
     * The attack found that the JDK server refuses these requests itself, before the API sees them, with an HTML page
     * (and 501 for an unknown transfer coding). That cannot be changed without another HTTP parser, so the claim was
     * narrowed (D18): only requests that reach the API get a JSON error. This test checks what is left of the claim:
     * each is refused with an error status, and the server goes on answering.
     */
    @Test
    void claim6_malformedHttpIsRefusedAndTheServerGoesOn() throws Exception {
        try (Running running = Running.start()) {
            int port = running.server.port();
            String host = "Host: 127.0.0.1:" + port + "\r\n";
            Map<String, String> requests = new java.util.LinkedHashMap<>();
            requests.put("bad request line", "GARBAGE\r\n" + host + "Connection: close\r\n\r\n");
            requests.put("bad Content-Length", "POST /api/products/add HTTP/1.1\r\n" + host + "Origin: http://127.0.0.1:" + port
                    + "\r\nContent-Length: abc\r\nConnection: close\r\n\r\n");
            requests.put("header without colon", "GET /api/metrics HTTP/1.1\r\n" + host + "NoColonHere\r\nConnection: close\r\n\r\n");
            requests.put("bad URI", "GET /api/search?q=mug|% HTTP/1.1\r\n" + host + "Connection: close\r\n\r\n");
            requests.put("unknown transfer coding", "POST /api/products/add HTTP/1.1\r\n" + host + "Origin: http://127.0.0.1:" + port
                    + "\r\nTransfer-Encoding: gzip\r\nConnection: close\r\n\r\n");
            List<String> bad = new ArrayList<>();
            for (var e : requests.entrySet()) {
                String answer = raw(port, e.getValue(), 5000);
                boolean ok = answer != null && answer.matches("(?s)HTTP/1\\.1 (4\\d\\d|501) .*");
                if (!ok) {
                    bad.add(e.getKey() + " -> " + (answer == null ? "no answer" : answer.replace("\r\n", " | ")));
                }
            }
            String after = raw(port, "GET /api/metrics HTTP/1.1\r\n" + host + "Connection: close\r\n\r\n", 5000);
            assertTrue(after != null && after.startsWith("HTTP/1.1 200"), "server stopped answering: " + after);
            assertTrue(bad.isEmpty(), "not refused:\n" + String.join("\n", bad));
        }
    }

    // ---- Claim 3: filters give exactly the products that pass ----

    /**
     * In the small catalogue every product is in every vector list (20 products, depth 100), so a filtered search must
     * answer min(10, number of products passing the filter) products, all passing.
     */
    @Test
    void claim3_filtersGiveExactlyThePassingProducts() throws Exception {
        try (Running running = Running.start()) {
            List<ShopProduct> products = running.pipeline.store().snapshot().products();
            TreeSet<Long> prices = new TreeSet<>();
            Set<Integer> brands = new HashSet<>();
            products.forEach(p -> {
                prices.add(p.priceCents());
                brands.add(p.category());
            });
            List<String> bad = new ArrayList<>();
            int checked = 0;
            for (String q : running.shop.queryTexts()) {
                for (Integer brand : brands) {
                    String brandName = running.shop.brandName(brand);
                    for (long min : new long[] {Long.MIN_VALUE, prices.first(), prices.ceiling(1500L), prices.last()}) {
                        for (long max : new long[] {Long.MAX_VALUE, prices.first(), prices.floor(3000L), prices.last()}) {
                            if (min != Long.MIN_VALUE && max != Long.MAX_VALUE && min > max) {
                                continue;
                            }
                            StringBuilder url = new StringBuilder("/api/search?q=" + enc(q));
                            if (brandName != null) {
                                url.append("&brand=").append(enc(brandName));
                            }
                            if (min != Long.MIN_VALUE) {
                                url.append("&minPrice=").append(min / 100).append('.').append(String.format("%02d", min % 100));
                            }
                            if (max != Long.MAX_VALUE) {
                                url.append("&maxPrice=").append(max / 100).append('.').append(String.format("%02d", max % 100));
                            }
                            final long lo = min;
                            final long hi = max;
                            List<ShopProduct> passing = products.stream().filter(p -> (brandName == null || p.category() == brand)
                                    && p.priceCents() >= lo && p.priceCents() <= hi).toList();
                            Http.Answer a = running.http.get(url.toString());
                            if (a.status() != 200) {
                                bad.add(url + " -> " + a.status() + " " + a.body());
                                continue;
                            }
                            @SuppressWarnings("unchecked")
                            List<Map<String, Object>> results = (List<Map<String, Object>>) JsonReader.object(a.body()).get("results");
                            Set<Long> passIds = new HashSet<>();
                            passing.forEach(p -> passIds.add(p.id()));
                            for (Map<String, Object> r : results) {
                                if (!passIds.contains((Long) r.get("id"))) {
                                    bad.add(url + ": product " + r.get("id") + " does not pass");
                                }
                            }
                            if (results.size() != Math.min(10, passing.size())) {
                                bad.add(url + ": " + results.size() + " results, " + passing.size() + " pass");
                            }
                            checked++;
                        }
                    }
                }
            }
            System.out.println("filters checked: " + checked + " searches");
            assertTrue(bad.isEmpty(), bad.size() + " wrong, first: " + bad.subList(0, Math.min(10, bad.size())));
        }
    }

    // ---- Claim 2: explain's arithmetic and ranks ----

    @Test
    @SuppressWarnings("unchecked")
    void claim2_explainArithmeticAndRanksAreRight() throws Exception {
        try (Running running = Running.start()) {
            List<String> bad = new ArrayList<>();
            for (String q : running.shop.queryTexts()) {
                for (String extra : new String[] {"", "&maxPrice=20", "&minPrice=10&maxPrice=40"}) {
                    Map<String, Object> e = JsonReader.object(running.http.get("/api/explain?q=" + enc(q) + extra).body());
                    List<Map<String, Object>> text = (List<Map<String, Object>>) e.get("text");
                    List<Map<String, Object>> vector = (List<Map<String, Object>>) e.get("vector");
                    List<Map<String, Object>> fused = (List<Map<String, Object>>) e.get("fused");
                    Map<Long, Integer> tr = new HashMap<>();
                    Map<Long, Integer> vr = new HashMap<>();
                    for (int i = 0; i < text.size(); i++) {
                        tr.put((Long) text.get(i).get("id"), i + 1);
                        assertEquals((long) (i + 1), text.get(i).get("rank"));
                        if (i > 0 && ((Number) text.get(i).get("score")).doubleValue() > ((Number) text.get(i - 1).get("score")).doubleValue()) {
                            bad.add(q + extra + ": text list not in score order at " + (i + 1));
                        }
                    }
                    for (int i = 0; i < vector.size(); i++) {
                        vr.put((Long) vector.get(i).get("id"), i + 1);
                        if (i > 0 && ((Number) vector.get(i).get("score")).doubleValue() > ((Number) vector.get(i - 1).get("score")).doubleValue()) {
                            bad.add(q + extra + ": vector list not in score order at " + (i + 1));
                        }
                    }
                    // expected fusion: every product of either list, by exact sum, then by id
                    Set<Long> all = new HashSet<>(tr.keySet());
                    all.addAll(vr.keySet());
                    List<Long> expected = new ArrayList<>(all);
                    java.util.function.Function<Long, java.math.BigDecimal> sum = id -> {
                        java.math.BigDecimal s = java.math.BigDecimal.ZERO;
                        java.math.MathContext mc = new java.math.MathContext(60);
                        if (tr.containsKey(id)) {
                            s = s.add(java.math.BigDecimal.ONE.divide(java.math.BigDecimal.valueOf(60 + tr.get(id)), mc));
                        }
                        if (vr.containsKey(id)) {
                            s = s.add(java.math.BigDecimal.ONE.divide(java.math.BigDecimal.valueOf(60 + vr.get(id)), mc));
                        }
                        return s;
                    };
                    expected.sort((a, b) -> {
                        int c = sum.apply(b).compareTo(sum.apply(a));
                        return c != 0 ? c : Long.compare(a, b);
                    });
                    expected = expected.subList(0, Math.min(10, expected.size()));
                    List<Long> got = new ArrayList<>();
                    for (Map<String, Object> f : fused) {
                        long id = (Long) f.get("id");
                        got.add(id);
                        Object t = f.get("textRank");
                        Object v = f.get("vectorRank");
                        if (!java.util.Objects.equals(t == null ? null : ((Long) t).intValue(), tr.get(id))
                                || !java.util.Objects.equals(v == null ? null : ((Long) v).intValue(), vr.get(id))) {
                            bad.add(q + extra + ": ranks of " + id + " shown " + t + "/" + v + " but lists say " + tr.get(id) + "/" + vr.get(id));
                        }
                        double s = ((Number) f.get("sum")).doubleValue();
                        if (Math.abs(s - sum.apply(id).doubleValue()) > 1e-12) {
                            bad.add(q + extra + ": sum of " + id + " is " + s);
                        }
                    }
                    if (!got.equals(expected)) {
                        bad.add(q + extra + ": fused " + got + " expected " + expected);
                    }
                    if (!e.get("fresh").equals(got)) {
                        bad.add(q + extra + ": fused " + got + " but fresh " + e.get("fresh"));
                    }
                }
            }
            assertTrue(bad.isEmpty(), bad.size() + " wrong, first: " + bad.subList(0, Math.min(10, bad.size())));
        }
    }

    // ---- Claim 1: answers equal a fresh search, with filters, while prices move across the filter bounds ----

    @Test
    void claim1_filteredAnswersStayRightWhilePricesCrossTheBounds() throws Exception {
        try (Running running = Running.start()) {
            List<ShopProduct> products = running.shop.firstLoad();
            AtomicBoolean stop = new AtomicBoolean();
            AtomicInteger changes = new AtomicInteger();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            long[] pricePool = {500, 999, 1000, 1001, 1999, 2000, 2001, 4999, 5000};
            Thread writer = Thread.ofPlatform().start(() -> {
                SplittableRandom r = new SplittableRandom(7);
                try {
                    while (!stop.get()) {
                        ShopProduct p = products.get(r.nextInt(products.size()));
                        running.pipeline.store().reprice(p.id(), pricePool[r.nextInt(pricePool.length)]);
                        changes.incrementAndGet();
                        Thread.sleep(r.nextInt(3));
                    }
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            String[] filters = {"&minPrice=10&maxPrice=20", "&maxPrice=9.99", "&minPrice=20.01", "&minPrice=10.00&maxPrice=10.00"};
            int explained = 0;
            int hits = 0;
            List<String> bad = new ArrayList<>();
            try {
                long end = System.nanoTime() + 15_000_000_000L;
                while (System.nanoTime() < end) {
                    for (String q : running.shop.queryTexts()) {
                        for (String f : filters) {
                            Map<String, Object> e = JsonReader.object(running.http.get("/api/explain?q=" + enc(q) + f).body());
                            if (!Boolean.TRUE.equals(e.get("same"))) {
                                bad.add(q + f + ": " + e.get("cached") + " but fresh " + e.get("fresh") + " fromCache " + e.get("fromCache"));
                            }
                            if (Boolean.TRUE.equals(e.get("fromCache"))) {
                                hits++;
                            }
                            explained++;
                        }
                    }
                }
            } finally {
                stop.set(true);
                writer.join();
            }
            assertEquals(null, failure.get());
            System.out.println("filtered explain: " + explained + " answers, " + hits + " from the cache, " + changes.get() + " changes");
            assertTrue(bad.isEmpty(), bad.size() + " wrong, first: " + bad.subList(0, Math.min(5, bad.size())));
        }
    }

    /**
     * One change at a time, then every query and filter read twice after the relay applied it: the second read is a hit,
     * and entries of filters that the changed product never passed survive the change. Every answer must equal the fresh
     * search of explain.
     */
    @Test
    void claim1_filteredCacheHitsStayRightAcrossChanges() throws Exception {
        try (Running running = Running.start()) {
            List<ShopProduct> products = running.shop.firstLoad();
            long[] pricePool = {500, 999, 1000, 1001, 1999, 2000, 2001, 4999, 5000};
            String[] filters = {"", "&minPrice=10&maxPrice=20", "&maxPrice=9.99", "&minPrice=20.01", "&minPrice=10.00&maxPrice=10.00"};
            SplittableRandom r = new SplittableRandom(11);
            int explained = 0;
            int hits = 0;
            List<String> bad = new ArrayList<>();
            for (int round = 0; round < 60; round++) {
                ShopProduct p = products.get(r.nextInt(products.size()));
                int what = r.nextInt(5);
                ProductStore store = running.pipeline.store();
                if (what == 0 && store.product(p.id()) != null) {
                    store.deleteExisting(p.id());
                } else if (store.product(p.id()) == null) {
                    store.insertNew(p);
                } else {
                    store.reprice(p.id(), pricePool[r.nextInt(pricePool.length)]);
                }
                running.waitForNoLag();
                for (int twice = 0; twice < 2; twice++) {
                    for (String q : running.shop.queryTexts()) {
                        for (String f : filters) {
                            Map<String, Object> e = JsonReader.object(running.http.get("/api/explain?q=" + enc(q) + f).body());
                            if (!Boolean.TRUE.equals(e.get("same"))) {
                                bad.add("round " + round + " " + q + f + ": " + e.get("cached") + " but fresh " + e.get("fresh"));
                            }
                            if (Boolean.TRUE.equals(e.get("fromCache"))) {
                                hits++;
                            }
                            explained++;
                        }
                    }
                }
            }
            System.out.println("filtered explain, one change at a time: " + explained + " answers, " + hits + " from the cache");
            assertTrue(hits > 0, "no hit was tested");
            assertTrue(bad.isEmpty(), bad.size() + " wrong, first: " + bad.subList(0, Math.min(5, bad.size())));
        }
    }

    /** How long 4 slow clients stop the server, and whether it answers again once they go. */
    @Test
    void claim6_howLongSlowClientsStopTheServer() throws Exception {
        try (Running running = Running.start()) {
            int port = running.server.port();
            List<Socket> slow = new ArrayList<>();
            long start = System.nanoTime();
            long answeredAfter = -1;
            try {
                for (int i = 0; i < 4; i++) {
                    Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
                    s.getOutputStream().write(("GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                    slow.add(s);
                }
                while ((System.nanoTime() - start) / 1_000_000_000L < 150) {
                    String answer = raw(port, "GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n", 5_000);
                    if (answer != null && answer.startsWith("HTTP/1.1 200")) {
                        answeredAfter = (System.nanoTime() - start) / 1_000_000;
                        break;
                    }
                }
            } finally {
                for (Socket s : slow) {
                    s.close();
                }
            }
            String later = raw(port, "GET /api/metrics HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n", 10_000);
            System.out.println("slow clients: first answer after " + answeredAfter + " ms (-1: none in 150 s); after they closed: "
                    + (later == null ? "no answer" : later.substring(0, 15)));
            assertTrue(answeredAfter >= 0 && answeredAfter < 5000, "the server answered nobody for " + answeredAfter + " ms");
        }
    }

    // ---- Claim 4: a refused change writes nothing ----

    @Test
    void claim4_refusedChangesWriteNothing() throws Exception {
        try (Running running = Running.start()) {
            ProductStore store = running.pipeline.store();
            long seq = store.lastSeq();
            int port = running.server.port();
            List<Http.Answer> answers = new ArrayList<>();
            answers.add(running.http.post("/api/products/999/price", "price=1.00")); // no such product
            answers.add(running.http.delete("/api/products/999"));
            answers.add(running.http.post("/api/products/add", "id=1")); // not set aside
            answers.add(running.http.post("/api/products/1/price", "price=-1"));
            answers.add(running.http.post("/api/products/1/price", "price=1.001"));
            answers.add(running.http.post("/api/products/1/price", "price=1&price=2"));
            answers.add(running.http.send("POST", "/api/products/1/price", Map.of("Origin", "http://evil.example",
                    "Content-Type", "application/x-www-form-urlencoded"), "price=1"));
            answers.add(running.http.send("POST", "/api/products/1/price", "evil.example:" + port, Map.of("Origin", running.http.origin(),
                    "Content-Type", "application/x-www-form-urlencoded"), "price=1"));
            answers.add(running.http.send("DELETE", "/api/products/1", Map.of("Origin", "null"), null));
            answers.add(running.http.send("DELETE", "/api/products/1", Map.of(), null));
            for (Http.Answer a : answers) {
                assertTrue(a.status() >= 400 && a.status() < 500 && a.body().contains("\"error\""), a.status() + " " + a.body());
            }
            assertEquals(seq, store.lastSeq(), "a refused change wrote a change number");
        }
    }
}
