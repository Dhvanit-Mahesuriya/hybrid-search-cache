package hybridcache.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hybridcache.core.CacheStats;
import hybridcache.core.Filter;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.pipeline.Pipeline;
import hybridcache.pipeline.ProductStore;
import hybridcache.search.ShopProduct;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The HTTP API of the demo, on the JDK's own HTTP server (D18). It binds to 127.0.0.1 only and has no login.
 *
 * <p>Every request must name this server in its {@code Host} header, so a web page on another site cannot reach it through
 * a DNS name that points to 127.0.0.1. Requests that change products must also come from a page of this server
 * ({@code Origin}), so another site cannot change products from the user's browser.
 */
public final class ApiServer implements AutoCloseable {
    static final int MAX_BODY_BYTES = 4096;

    /** What a handler gets: the method, the parameters of the URL and the form fields of the body. */
    record Request(String method, String path, List<String> pathParts, Map<String, String> parameters, Map<String, String> form) {
        String parameter(String name) {
            return parameters.get(name);
        }
    }

    private record Route(String method, Pattern path, Handler handler) {
    }

    record Response(int status, String contentType, byte[] body) {
        static Response json(Object value) {
            return new Response(200, "application/json; charset=utf-8", Json.write(value).getBytes(StandardCharsets.UTF_8));
        }
    }

    @FunctionalInterface
    interface Handler {
        Response handle(Request request);
    }

    /**
     * Seconds from the start of a request to the start of its answer, and for sending the answer. The JDK server counts
     * the time the handler waits for the read lock too, so this must be far longer than that wait can be.
     */
    static final int MAX_REQUEST_SECONDS = 20;
    static final int MAX_RESPONSE_SECONDS = 20;

    static {
        // The JDK server has no time limit of its own: a client that sends half a request keeps its connection and its
        // thread for ever (found by the attack at the end of M5). With these limits its timer closes such a connection.
        // They are read once, when the JDK server is first used.
        System.setProperty("sun.net.httpserver.maxReqTime", String.valueOf(MAX_REQUEST_SECONDS));
        System.setProperty("sun.net.httpserver.maxRspTime", String.valueOf(MAX_RESPONSE_SECONDS));
    }

    private final Pipeline pipeline;
    private final Shop shop;
    private final HttpServer http;
    private final ExecutorService threads;
    private final int port;
    private final List<Route> routes = new ArrayList<>();
    private final AtomicLong refused = new AtomicLong();
    private final AtomicLong serverErrors = new AtomicLong();
    private final TtlPanel ttlPanel = new TtlPanel(); // empty at every start (D20)

    private ApiServer(Pipeline pipeline, Shop shop, int port) throws IOException {
        this.pipeline = pipeline;
        this.shop = shop;
        this.http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 50);
        this.port = http.getAddress().getPort();
        // One virtual thread per request: a client that sends its request slowly holds only its own thread. With a
        // fixed pool of 4, as first built, 4 such clients stopped every answer (the attack at the end of M5).
        this.threads = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("http-", 1).factory());
        route("GET", "/api/metrics", this::metrics);
        route("GET", "/api/search", this::search);
        route("GET", "/api/explain", this::explain);
        route("GET", "/api/suggest", r -> Response.json(Map.of("queries", shop.suggest(required(r, "prefix")))));
        route("GET", "/api/brands", r -> Response.json(Map.of("brands", shop.brands(required(r, "prefix")))));
        route("POST", "/api/products/(\\d{1,18})/price", this::reprice);
        route("DELETE", "/api/products/(\\d{1,18})", this::delete);
        route("POST", "/api/products/add", this::add);
        route("GET", "/api/products/set-aside", this::setAside);
        route("GET", "/api/changes/recent", r -> Response.json(Map.of("changes", recent())));
        page("/", "index.html", "text/html; charset=utf-8");
        page("/rank-lab.js", "rank-lab.js", "text/javascript; charset=utf-8");
        page("/rank-lab.css", "rank-lab.css", "text/css; charset=utf-8");
        http.createContext("/", this::exchange);
        http.setExecutor(threads);
        http.start();
    }

    /** Starts the server on 127.0.0.1; port 0 takes a free one. */
    public static ApiServer start(Pipeline pipeline, Shop shop, int port) {
        try {
            return new ApiServer(pipeline, shop, port);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public int port() {
        return port;
    }

    public InetSocketAddress address() {
        return http.getAddress();
    }

    /** The three files of the Rank Lab, read once at the start. */
    private void page(String path, String file, String type) throws IOException {
        byte[] body;
        try (InputStream in = ApiServer.class.getResourceAsStream(file)) {
            if (in == null) {
                throw new IOException("missing resource " + file);
            }
            body = in.readAllBytes();
        }
        Response response = new Response(200, type, body);
        route("GET", Pattern.quote(path), r -> response);
    }

    /** {@code path} is a regular expression; its groups are the request's path parts. */
    private void route(String method, String path, Handler handler) {
        routes.add(new Route(method, Pattern.compile(path), handler));
    }

    private void exchange(HttpExchange exchange) {
        Response response;
        try {
            response = answer(exchange);
        } catch (ApiException e) {
            refused.incrementAndGet();
            response = error(e.status(), e.getMessage());
        } catch (RuntimeException | Error e) { // answered and counted; the server goes on
            serverErrors.incrementAndGet();
            response = error(500, "error in the server: " + e);
        }
        send(exchange, response);
    }

    private Response answer(HttpExchange exchange) {
        checkHost(exchange);
        String path = exchange.getRequestURI().getRawPath();
        String method = exchange.getRequestMethod();
        List<String> allowed = new ArrayList<>();
        for (Route route : routes) {
            Matcher m = route.path().matcher(path);
            if (!m.matches()) {
                continue;
            }
            if (!route.method().equals(method)) {
                allowed.add(route.method());
                continue;
            }
            if (!method.equals("GET")) {
                checkOrigin(exchange);
            }
            List<String> parts = new ArrayList<>();
            for (int g = 1; g <= m.groupCount(); g++) {
                parts.add(m.group(g));
            }
            Map<String, String> form = form(exchange);
            return route.handler().handle(new Request(method, path, parts, parse(exchange.getRequestURI().getRawQuery()), form));
        }
        if (allowed.isEmpty()) {
            throw new ApiException(404, "no such path: " + path);
        }
        exchange.getResponseHeaders().set("Allow", String.join(", ", allowed));
        throw new ApiException(405, method + " is not allowed on " + path + "; use " + String.join(" or ", allowed));
    }

    /** Only 127.0.0.1 or localhost with this port. Another name could be a DNS name of an attacker that points here. */
    private void checkHost(HttpExchange exchange) {
        List<String> hosts = exchange.getRequestHeaders().get("Host");
        String host = hosts == null || hosts.size() != 1 ? null : hosts.getFirst().toLowerCase(Locale.ROOT);
        if (!(("127.0.0.1:" + port).equals(host) || ("localhost:" + port).equals(host))) {
            throw new ApiException(403, "the Host header must be 127.0.0.1:" + port + " or localhost:" + port + ", not " + hosts);
        }
    }

    /** A browser always sends Origin with POST and DELETE. A missing one is refused too. */
    private void checkOrigin(HttpExchange exchange) {
        List<String> origins = exchange.getRequestHeaders().get("Origin");
        String origin = origins == null || origins.size() != 1 ? null : origins.getFirst().toLowerCase(Locale.ROOT);
        if (!(("http://127.0.0.1:" + port).equals(origin) || ("http://localhost:" + port).equals(origin))) {
            throw new ApiException(403, "changes are accepted only from a page of this server (Origin http://127.0.0.1:"
                    + port + " or http://localhost:" + port + "), not " + origins);
        }
    }

    private static Map<String, String> form(HttpExchange exchange) {
        byte[] body;
        try (InputStream in = exchange.getRequestBody()) {
            body = in.readNBytes(MAX_BODY_BYTES + 1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (body.length > MAX_BODY_BYTES) {
            throw new ApiException(413, "the body is larger than " + MAX_BODY_BYTES + " bytes");
        }
        if (body.length == 0) {
            return Map.of();
        }
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
            throw new ApiException(415, "the body must be application/x-www-form-urlencoded, not " + type);
        }
        return parse(new String(body, StandardCharsets.UTF_8));
    }

    /** Parameters as {@code a=1&b=2}. A name given twice is refused: which one would count is not clear. */
    static Map<String, String> parse(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name;
            String value;
            try {
                name = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
                value = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new ApiException(400, "a parameter is not URL-encoded correctly: " + pair);
            }
            if (out.put(name, value) != null) {
                throw new ApiException(400, "the parameter " + name + " is given twice");
            }
        }
        return out;
    }

    private static Response error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return new Response(status, "application/json; charset=utf-8", Json.write(body).getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, Response response) {
        try (exchange; OutputStream out = exchange.getResponseBody()) {
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Type", response.contentType());
            headers.set("Cache-Control", "no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            // The page loads only its own files: no inline script, nothing from other sites, and no framing.
            headers.set("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            headers.set("Referrer-Policy", "no-referrer");
            exchange.sendResponseHeaders(response.status(), response.body().length == 0 ? -1 : response.body().length);
            out.write(response.body());
        } catch (IOException e) {
            // the client went away; there is no one to answer
        }
    }

    private static String required(Request r, String name) {
        String value = r.parameter(name);
        if (value == null) {
            throw new ApiException(400, "the parameter " + name + " is missing");
        }
        return value;
    }

    /** The query and its filter from {@code q}, {@code brand}, {@code minPrice} and {@code maxPrice} (dollars). */
    private Query query(Request r) {
        int category = Filter.ANY_CATEGORY;
        String brand = r.parameter("brand");
        if (brand != null && !brand.isBlank()) {
            Integer number = shop.brand(brand);
            if (number == null) {
                throw new ApiException(400, "unknown brand: " + brand);
            }
            category = number;
        }
        long min = cents("minPrice", r.parameter("minPrice"), Filter.ANY.minPriceCents());
        long max = cents("maxPrice", r.parameter("maxPrice"), Filter.ANY.maxPriceCents());
        if (min > max) {
            throw new ApiException(400, "minPrice must not be above maxPrice");
        }
        String text = required(r, "q");
        Query query = shop.query(text, new Filter(category, min, max));
        if (query == null) {
            throw new ApiException(400, "\"" + text + "\" is not one of the " + shop.queryCount()
                    + " queries that can be searched; M5 has no embedding model, so only these queries have a vector");
        }
        return query;
    }

    private static final Pattern PRICE = Pattern.compile("\\d{1,9}(\\.\\d{1,2})?");

    /** A price in dollars with at most two decimals, as cents. Empty or missing: {@code otherwise}. */
    static long cents(String name, String value, long otherwise) {
        if (value == null || value.isBlank()) {
            return otherwise;
        }
        if (!PRICE.matcher(value.strip()).matches()) {
            throw new ApiException(400, name + " must be a price in dollars such as 19.99, not " + value);
        }
        return new BigDecimal(value.strip()).movePointRight(2).longValueExact();
    }

    /** The engine refuses input it has no exact answer for; that is the request's fault, not the server's. */
    private static <T> T engine(Supplier<T> call) {
        try {
            return call.get();
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "refused by the engine: " + e.getMessage());
        }
    }

    private Response search(Request r) {
        Query query = query(r);
        Pipeline.Answer a = engine(() -> pipeline.answer(query));
        Map<String, Object> out = described(r, query);
        out.put("fromCache", a.fromCache());
        List<Object> results = new ArrayList<>();
        for (int i = 0; i < a.ids().size(); i++) {
            Map<String, Object> p = product(a.products().get(a.ids().get(i)), a.ids().get(i));
            p.put("rank", i + 1);
            results.add(p);
        }
        out.put("results", results);
        return Response.json(out);
    }

    private Response explain(Request r) {
        Query query = query(r);
        Pipeline.Explained e = engine(() -> pipeline.explain(query));
        Pipeline.Settings s = pipeline.settings();
        Map<String, Object> out = described(r, query);
        out.put("fromCache", e.cached().fromCache());
        out.put("cached", e.cached().ids());
        out.put("fresh", e.fresh());
        out.put("same", e.cached().ids().equals(e.fresh()));
        out.put("rrfConstant", s.rrfConstant());
        out.put("depth", s.depthL());
        out.put("topK", s.topK());
        out.put("text", list(e.text(), e.products()));
        out.put("vector", list(e.vector(), e.products()));
        Map<Long, Integer> textRanks = ranks(e.text());
        Map<Long, Integer> vectorRanks = ranks(e.vector());
        List<Object> fused = new ArrayList<>();
        for (int i = 0; i < e.fresh().size(); i++) {
            long id = e.fresh().get(i);
            Map<String, Object> p = product(e.products().get(id), id);
            p.put("rank", i + 1);
            Integer t = textRanks.get(id);
            Integer v = vectorRanks.get(id);
            p.put("textRank", t);
            p.put("vectorRank", v);
            List<String> terms = new ArrayList<>();
            double sum = 0;
            for (Integer rank : new Integer[] {t, v}) {
                if (rank != null) {
                    terms.add("1/(" + s.rrfConstant() + "+" + rank + ")");
                    sum += 1.0 / (s.rrfConstant() + rank);
                }
            }
            p.put("arithmetic", String.join(" + ", terms));
            p.put("sum", sum); // for showing only; the order comes from exact fractions (Rrf)
            fused.add(p);
        }
        out.put("fused", fused);
        out.put("ttl", ttlAnswer(query, e));
        return Response.json(out);
    }

    private Map<String, Object> described(Request r, Query query) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", r.parameter("q"));
        out.put("brand", query.filter().category() == Filter.ANY_CATEGORY ? null : shop.brandName(query.filter().category()));
        out.put("minPriceCents", query.filter().minPriceCents() == Filter.ANY.minPriceCents() ? null : query.filter().minPriceCents());
        out.put("maxPriceCents", query.filter().maxPriceCents() == Filter.ANY.maxPriceCents() ? null : query.filter().maxPriceCents());
        return out;
    }

    private List<Object> list(List<ScoredId> list, Map<Long, ShopProduct> products) {
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            ScoredId s = list.get(i);
            Map<String, Object> p = product(products.get(s.productId()), s.productId());
            p.put("rank", i + 1);
            p.put("score", s.score());
            out.add(p);
        }
        return out;
    }

    private static Map<Long, Integer> ranks(List<ScoredId> list) {
        Map<Long, Integer> out = new HashMap<>();
        for (int i = 0; i < list.size(); i++) {
            out.put(list.get(i).productId(), i + 1);
        }
        return out;
    }

    /**
     * The TTL panel (D20, section 2): what a TTL cache would answer now, for showing only. It gets the fresh answer that
     * explain has made; it never answers a search and never touches the pipeline's cache.
     */
    private Map<String, Object> ttlAnswer(Query query, Pipeline.Explained e) {
        TtlPanel.Shown shown = ttlPanel.answer(query.key(), e.fresh());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ttlRequests", ttlPanel.ttl());
        out.put("fromTtlCache", shown.fromTtlCache());
        out.put("age", shown.age());
        out.put("stale", shown.stale());
        List<Object> results = new ArrayList<>();
        for (int i = 0; i < shown.ids().size(); i++) {
            long id = shown.ids().get(i);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("rank", i + 1);
            p.put("id", id);
            ShopProduct now = e.products().get(id);
            if (now == null) { // not in the lists of this answer: it may have left the price band, or be deleted
                now = engine(() -> pipeline.store().product(id));
            }
            p.put("title", now == null ? null : now.text()); // null: deleted
            p.put("priceCents", now == null ? null : now.priceCents());
            p.put("inFresh", e.fresh().contains(id));
            results.add(p);
        }
        out.put("results", results);
        out.put("answers", ttlPanel.answers());
        out.put("staleAnswers", ttlPanel.staleAnswers());
        return out;
    }

    private Map<String, Object> product(ShopProduct p, long id) {
        if (p == null) {
            throw new IllegalStateException("product " + id + " is in an answer but not in the index");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", p.id());
        out.put("title", p.text());
        out.put("brand", shop.brandName(p.category()));
        out.put("priceCents", p.priceCents());
        return out;
    }

    /** Changes go through the store, which writes the outbox row in the same transaction (D17). */
    private static long store(Supplier<Long> change) {
        try {
            return change.get();
        } catch (ProductStore.Refused e) {
            throw new ApiException(409, e.getMessage());
        }
    }

    private static long id(Request r) {
        return Long.parseLong(r.pathParts().getFirst()); // at most 18 digits, so it fits
    }

    private Response changed(long seq, long productId, String kind) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seq", seq);
        out.put("productId", productId);
        out.put("kind", kind);
        return Response.json(out);
    }

    private Response reprice(Request r) {
        long id = id(r);
        String price = r.form().get("price");
        if (price == null || price.isBlank()) {
            throw new ApiException(400, "the form field price is missing");
        }
        long cents = cents("price", price, 0);
        return changed(store(() -> pipeline.store().reprice(id, cents)), id, "update");
    }

    private Response delete(Request r) {
        long id = id(r);
        return changed(store(() -> pipeline.store().deleteExisting(id)), id, "delete");
    }

    /** Adds one of the products set aside: their vectors exist, and M5 has no model to make new ones. */
    private Response add(Request r) {
        String raw = r.form().get("id");
        if (raw == null || !raw.matches("\\d{1,18}")) {
            throw new ApiException(400, "the form field id must be the ID of a product set aside, not " + raw);
        }
        long id = Long.parseLong(raw);
        ShopProduct p = shop.setAside(id);
        if (p == null) {
            throw new ApiException(400, "product " + id + " is not one of the products set aside");
        }
        return changed(store(() -> pipeline.store().insertNew(p)), id, "add");
    }

    /** Up to 20 products set aside that are not in the store, so the page can offer them. */
    private Response setAside(Request r) {
        List<Object> out = new ArrayList<>();
        for (ShopProduct p : shop.setAsideProducts()) {
            if (out.size() >= 20) {
                break;
            }
            if (pipeline.store().product(p.id()) == null) {
                out.add(product(p, p.id()));
            }
        }
        return Response.json(Map.of("products", out));
    }

    private List<Object> recent() {
        List<Object> out = new ArrayList<>();
        for (Pipeline.AppliedChange c : pipeline.recentChanges()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", c.seq());
            m.put("productId", c.productId());
            m.put("kind", c.kind());
            m.put("deletedFromCache", c.deletedFromCache());
            m.put("cacheEmptied", c.cacheEmptied());
            m.put("epoch", c.epoch());
            out.add(m);
        }
        return out;
    }

    private Response metrics(Request request) {
        Pipeline.Stats s = pipeline.stats();
        CacheStats cache = pipeline.cacheStats();
        Throwable failure = pipeline.relayFailure();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hits", cache.hits());
        out.put("misses", cache.misses());
        out.put("lag", s.lag());
        out.put("appliedSeq", s.appliedSeq());
        out.put("databaseSeq", s.databaseSeq());
        out.put("epoch", s.epoch());
        out.put("cacheEmptiedBecauseScoringFailed", s.cacheEmptied());
        out.put("scoringFailures", s.scoringFailures());
        out.put("duplicatesIgnored", s.duplicatesIgnored());
        out.put("gapsWaited", s.gapsWaited());
        out.put("relayRetries", s.relayRetries());
        out.put("relayStopped", failure != null);
        out.put("relayFailure", failure == null ? null : failure.toString());
        out.put("refusedRequests", refused.get());
        out.put("serverErrors", serverErrors.get());
        return Response.json(out);
    }

    @Override
    public void close() {
        http.stop(0);
        threads.shutdownNow();
    }
}
