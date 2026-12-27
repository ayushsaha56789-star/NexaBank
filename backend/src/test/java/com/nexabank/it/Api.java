package com.nexabank.it;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A small HTTP client for the running test server. Paths are relative to {@code /api/v1} unless
 * they start with {@code /api/} or {@code /actuator}. No cookies are kept: tests pass the refresh
 * cookie explicitly, so every request shows exactly what it sends.
 *
 * <pre>{@code
 * Res r = api.post("/transfers").bearer(token).stepUp(t).idempotencyKey(k).json(body).send();
 * assertThat(r.status()).isEqualTo(200);
 * BigDecimal balance = r.json().path("account").path("balance").decimalValue();
 * }</pre>
 */
public final class Api {

    public static final JsonMapper JSON = JsonMapper.builder().build();
    /** The app origin allowed by application-test.yml. */
    public static final String APP_ORIGIN = "http://localhost:4200";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String base;

    public Api(int port) {
        this.base = "http://127.0.0.1:" + port;
    }

    public Request get(String path) {
        return new Request("GET", path);
    }

    public Request post(String path) {
        return new Request("POST", path);
    }

    public Request put(String path) {
        return new Request("PUT", path);
    }

    public Request patch(String path) {
        return new Request("PATCH", path);
    }

    public Request delete(String path) {
        return new Request("DELETE", path);
    }

    public Request request(String method, String path) {
        return new Request(method, path);
    }

    public final class Request {
        private final String method;
        private final String path;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private String body;

        private Request(String method, String path) {
            this.method = method;
            this.path = path;
        }

        /** A JSON body: a Map, a record, a List, or a String that is already JSON. */
        public Request json(Object value) {
            this.body = value instanceof String s ? s : JSON.writeValueAsString(value);
            headers.putIfAbsent("Content-Type", "application/json");
            return this;
        }

        public Request body(String raw, String contentType) {
            this.body = raw;
            headers.put("Content-Type", contentType);
            return this;
        }

        public Request bearer(String accessToken) {
            return header("Authorization", "Bearer " + accessToken);
        }

        public Request as(Session s) {
            return bearer(s.accessToken());
        }

        public Request stepUp(String token) {
            return header("X-Step-Up-Token", token);
        }

        public Request idempotencyKey(String key) {
            return header("Idempotency-Key", key);
        }

        /** The refresh cookie, as the browser would send it to /auth/refresh and /auth/logout. */
        public Request refreshCookie(String value) {
            return header("Cookie", "nexa_rt=" + value);
        }

        /** {@code X-Requested-With: NexaBank}, needed on refresh and logout. */
        public Request csrf() {
            return header("X-Requested-With", "NexaBank");
        }

        public Request origin(String origin) {
            return header("Origin", origin);
        }

        public Request header(String name, String value) {
            headers.put(name, value);
            return this;
        }

        public Res send() {
            String url = path.startsWith("/api/") || path.startsWith("/actuator") ? base + path : base + "/api/v1" + path;
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(body));
            headers.forEach(b::header);
            try {
                HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
                return new Res(r.statusCode(), r.headers(), r.body());
            } catch (IOException e) {
                throw new IllegalStateException(method + " " + path + " failed: " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(method + " " + path + " interrupted", e);
            }
        }
    }

    /** A response. {@link #toString()} is what assertion failures print. */
    public record Res(int status, HttpHeaders headers, String text) {

        public JsonNode json() {
            return text == null || text.isBlank() ? JSON.missingNode() : JSON.readTree(text);
        }

        /** The error {@code code}, or null. */
        public String code() {
            return str(json().path("code"));
        }

        /** A top-level string (or number, as text) field, or null when absent. */
        public String field(String name) {
            return str(json().path(name));
        }

        public Optional<String> header(String name) {
            return headers.firstValue(name);
        }

        /** The Set-Cookie line for the refresh cookie, if this response set or cleared it. */
        public Optional<String> refreshSetCookie() {
            List<String> all = headers.allValues("Set-Cookie");
            return all.stream().filter(c -> c.startsWith("nexa_rt=")).findFirst();
        }

        /** The new refresh cookie value; empty when the response set none or cleared it. */
        public Optional<String> refreshCookie() {
            return refreshSetCookie().map(c -> c.substring("nexa_rt=".length(), c.indexOf(';') < 0 ? c.length()
                    : c.indexOf(';'))).filter(v -> !v.isEmpty());
        }

        @Override
        public String toString() {
            String shown = text == null ? "" : text.length() > 600 ? text.substring(0, 600) + "…" : text;
            return "HTTP " + status + " " + shown;
        }

        static String str(JsonNode n) {
            return n == null || n.isMissingNode() || n.isNull() ? null : n.asString();
        }
    }

    /** A signed-in client: its access token, refresh cookie and who it is. */
    public record Session(String userId, String email, String password, String accessToken, String refreshCookie) {
        @Override
        public String toString() {
            return "Session[" + userId + "]";
        }
    }
}
