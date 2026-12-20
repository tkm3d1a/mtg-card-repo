package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.List;

import com.tkforgeworks.cardworks.common.config.CardworksProperties;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Thin client for the tcgcsv endpoints the price sync needs. Requests are spaced by
 * {@code cardworks.tcgcsv.request-spacing} and carry {@code cardworks.tcgcsv.user-agent}.
 * Not thread-safe by design: the sync is a single sequential job.
 */
@Component
public class TcgcsvClient {

    /** tcgcsv writes e.g. {@code 2026-10-29T20:06:01+0000}; accept {@code +00:00} too. */
    private static final DateTimeFormatter BUILD_TIMESTAMP = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .appendPattern("[XXX][XX]")
            .toFormatter();

    private static final TypeReference<TcgcsvEnvelope<TcgcsvGroup>> GROUPS = new TypeReference<>() { };
    private static final TypeReference<TcgcsvEnvelope<TcgcsvPrice>> PRICES = new TypeReference<>() { };
    private static final TypeReference<TcgcsvEnvelope<TcgcsvProduct>> PRODUCTS = new TypeReference<>() { };

    private final CardworksProperties.Tcgcsv config;
    private final JsonMapper json;
    private final HttpClient http;
    private long lastRequestNanos;
    private int requestCount;

    public TcgcsvClient(CardworksProperties properties, JsonMapper json) {
        this.config = properties.tcgcsv();
        this.json = json;
        this.http = HttpClient.newBuilder()
                .proxy(ProxySelector.getDefault())
                .connectTimeout(config.requestTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** When tcgcsv last rebuilt its data. */
    public Instant lastUpdated() {
        String body = new String(get("/last-updated.txt"), StandardCharsets.UTF_8).trim();
        return parseBuildTimestamp(body);
    }

    public List<TcgcsvGroup> groups(int categoryId) {
        return results(get("/tcgplayer/" + categoryId + "/groups"), GROUPS);
    }

    public List<TcgcsvProduct> products(int categoryId, int groupId) {
        return results(get("/tcgplayer/" + categoryId + "/" + groupId + "/products"), PRODUCTS);
    }

    public List<TcgcsvPrice> prices(int categoryId, int groupId) {
        return results(get("/tcgplayer/" + categoryId + "/" + groupId + "/prices"), PRICES);
    }

    /** Requests sent by this client since it was created; for logging and tests. */
    public int requestCount() {
        return requestCount;
    }

    static Instant parseBuildTimestamp(String text) {
        return OffsetDateTime.parse(text, BUILD_TIMESTAMP).toInstant();
    }

    private <T> List<T> results(byte[] body, TypeReference<TcgcsvEnvelope<T>> type) {
        TcgcsvEnvelope<T> envelope = json.readValue(body, type);
        if (!envelope.success()) {
            throw new TcgcsvException("tcgcsv reported failure: " + envelope.errors());
        }
        return envelope.results() == null ? List.of() : envelope.results();
    }

    private byte[] get(String path) {
        pace();
        URI uri = config.baseUrl().resolve(path);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(config.requestTimeout())
                .header("User-Agent", config.userAgent())
                .header("Accept", "application/json, text/plain")
                .GET()
                .build();
        try {
            requestCount++;
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                byte[] body = in.readAllBytes();
                if (response.statusCode() != 200) {
                    throw new TcgcsvException("GET " + uri + " answered HTTP " + response.statusCode());
                }
                return body;
            }
        } catch (IOException e) {
            throw new TcgcsvException("GET " + uri + " failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TcgcsvException("GET " + uri + " interrupted", e);
        }
    }

    private void pace() {
        Duration spacing = config.requestSpacing();
        if (lastRequestNanos != 0 && !spacing.isZero()) {
            long waitNanos = spacing.toNanos() - (System.nanoTime() - lastRequestNanos);
            if (waitNanos > 0) {
                try {
                    Thread.sleep(Duration.ofNanos(waitNanos));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new TcgcsvException("interrupted while pacing requests", e);
                }
            }
        }
        lastRequestNanos = System.nanoTime();
    }
}
