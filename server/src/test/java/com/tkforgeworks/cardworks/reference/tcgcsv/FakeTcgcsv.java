package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** In-process stand-in for tcgcsv.com: serves whatever bodies a test puts in. */
final class FakeTcgcsv implements AutoCloseable {

    final Map<String, String> bodies = new ConcurrentHashMap<>();
    final Map<String, Integer> statuses = new ConcurrentHashMap<>();
    final List<String> requestedPaths = new CopyOnWriteArrayList<>();
    final List<String> userAgents = new CopyOnWriteArrayList<>();
    private final HttpServer server;

    FakeTcgcsv() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    void lastUpdated(String timestamp) {
        bodies.put("/last-updated.txt", timestamp);
    }

    void groups(int categoryId, String resultsJson) {
        bodies.put("/tcgplayer/" + categoryId + "/groups", envelope(resultsJson));
    }

    void products(int categoryId, int groupId, String resultsJson) {
        bodies.put("/tcgplayer/" + categoryId + "/" + groupId + "/products", envelope(resultsJson));
    }

    void prices(int categoryId, int groupId, String resultsJson) {
        bodies.put("/tcgplayer/" + categoryId + "/" + groupId + "/prices", envelope(resultsJson));
    }

    void reset() {
        bodies.clear();
        statuses.clear();
        requestedPaths.clear();
        userAgents.clear();
    }

    static String envelope(String resultsJson) {
        return "{\"totalItems\":0,\"success\":true,\"errors\":[],\"results\":" + resultsJson + "}";
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requestedPaths.add(path);
        userAgents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
        String body = bodies.get(path);
        int status = statuses.getOrDefault(path, body == null ? 404 : 200);
        byte[] bytes = (body == null ? "not found" : body).getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
