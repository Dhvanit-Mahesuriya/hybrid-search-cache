package hybridcache.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hybridcache.core.CacheStats;
import hybridcache.pipeline.Pipeline;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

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
    record Request(String method, String path, Map<String, String> parameters, Map<String, String> form) {
        String parameter(String name) {
            return parameters.get(name);
        }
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

    private final Pipeline pipeline;
    private final HttpServer http;
    private final ExecutorService threads;
    private final int port;
    private final Map<String, Map<String, Handler>> routes = new LinkedHashMap<>();
    private final AtomicLong refused = new AtomicLong();
    private final AtomicLong serverErrors = new AtomicLong();

    private ApiServer(Pipeline pipeline, int port) throws IOException {
        this.pipeline = pipeline;
        this.http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 50);
        this.port = http.getAddress().getPort();
        this.threads = Executors.newFixedThreadPool(4, Thread.ofPlatform().name("http-", 1).daemon().factory());
        route("GET", "/api/metrics", this::metrics);
        http.createContext("/", this::exchange);
        http.setExecutor(threads);
        http.start();
    }

    /** Starts the server on 127.0.0.1; port 0 takes a free one. */
    public static ApiServer start(Pipeline pipeline, int port) {
        try {
            return new ApiServer(pipeline, port);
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

    private void route(String method, String path, Handler handler) {
        routes.computeIfAbsent(path, p -> new LinkedHashMap<>()).put(method, handler);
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
        Map<String, Handler> byMethod = routes.get(path);
        if (byMethod == null) {
            throw new ApiException(404, "no such path: " + path);
        }
        String method = exchange.getRequestMethod();
        Handler handler = byMethod.get(method);
        if (handler == null) {
            exchange.getResponseHeaders().set("Allow", String.join(", ", byMethod.keySet()));
            throw new ApiException(405, method + " is not allowed on " + path + "; use " + String.join(" or ", byMethod.keySet()));
        }
        if (!method.equals("GET")) {
            checkOrigin(exchange);
        }
        Map<String, String> form = form(exchange);
        return handler.handle(new Request(method, path, parse(exchange.getRequestURI().getRawQuery()), form));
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
            exchange.sendResponseHeaders(response.status(), response.body().length == 0 ? -1 : response.body().length);
            out.write(response.body());
        } catch (IOException e) {
            // the client went away; there is no one to answer
        }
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
