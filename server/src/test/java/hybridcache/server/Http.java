package hybridcache.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sends HTTP requests over a plain socket, so a test can set any header, also {@code Host}, which the JDK's client does not
 * let a caller choose.
 */
final class Http {
    record Answer(int status, String body, Map<String, String> headers) {
    }

    private final int port;

    Http(int port) {
        this.port = port;
    }

    String origin() {
        return "http://127.0.0.1:" + port;
    }

    Answer get(String target) {
        return send("GET", target, Map.of(), null);
    }

    /** A change from a page of this server: with its Origin. */
    Answer post(String target, String form) {
        return send("POST", target, Map.of("Origin", origin(), "Content-Type", "application/x-www-form-urlencoded"), form);
    }

    Answer delete(String target) {
        return send("DELETE", target, Map.of("Origin", origin()), null);
    }

    /** {@code headers} without Host: it is 127.0.0.1 with the port, unless given in {@code host}. */
    Answer send(String method, String target, Map<String, String> headers, String body) {
        return send(method, target, "127.0.0.1:" + port, headers, body);
    }

    Answer send(String method, String target, String host, Map<String, String> headers, String body) {
        byte[] content = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder(method + " " + target + " HTTP/1.1\r\n");
        if (host != null) {
            head.append("Host: ").append(host).append("\r\n");
        }
        headers.forEach((k, v) -> head.append(k).append(": ").append(v).append("\r\n"));
        head.append("Content-Length: ").append(content.length).append("\r\nConnection: close\r\n\r\n");
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(30_000);
            OutputStream out = socket.getOutputStream();
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(content);
            out.flush();
            return read(socket.getInputStream());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Answer read(InputStream in) throws IOException {
        byte[] all = in.readAllBytes();
        String text = new String(all, StandardCharsets.UTF_8);
        int end = text.indexOf("\r\n\r\n");
        String[] lines = text.substring(0, end).split("\r\n");
        int status = Integer.parseInt(lines[0].split(" ")[1]);
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            headers.put(lines[i].substring(0, colon).strip().toLowerCase(), lines[i].substring(colon + 1).strip());
        }
        return new Answer(status, text.substring(end + 4), headers); // the server always sends Content-Length
    }
}
