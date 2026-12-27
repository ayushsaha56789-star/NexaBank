package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

/**
 * The HTTP layer: security headers, CORS, body limits, malformed input, methods, error shape, and
 * that nothing a client sends in headers or the query string is trusted where it shouldn't be.
 */
class HttpHardeningIntegrationTest extends IntegrationTestBase {

    private static final Pattern UUID_SHAPE = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final String EVIL = "https://evil.example";

    @Value("${local.server.port}")
    private int serverPort;

    @Test
    void everyResponseCarriesTheSecurityHeaders() {
        Session s = newCustomer();
        List<Res> responses = List.of(api.get("/me").as(s).send(), api.get("/me").send(),
                api.post("/auth/login").json(Map.of("email", uniqueEmail(), "password", "Nope#Nope2027")).send(),
                api.get("/admin/audit").as(s).send(), api.get("/nothing-here").as(s).send());
        for (Res r : responses) {
            assertThat(r.header("Content-Security-Policy").orElse("")).as("CSP on %s", r)
                    .contains("default-src 'none'").contains("frame-ancestors 'none'");
            assertThat(r.header("X-Frame-Options")).as("%s", r).contains("DENY");
            assertThat(r.header("X-Content-Type-Options")).as("%s", r).contains("nosniff");
            assertThat(r.header("Referrer-Policy")).as("%s", r).contains("no-referrer");
            assertThat(r.header("Permissions-Policy").orElse("")).as("%s", r).contains("camera=()");
            assertThat(r.header("Cross-Origin-Resource-Policy")).as("%s", r).contains("same-origin");
            assertThat(r.header("Cache-Control").orElse("")).as("%s", r).contains("no-store");
            assertThat(r.header("X-Request-Id").orElse("")).as("%s", r).matches(UUID_SHAPE);
            assertThat(r.header("Server").orElse("")).as("no server banner").doesNotContainIgnoringCase("tomcat");
            assertThat(r.header("X-Powered-By")).isEmpty();
            assertThat(r.headers().allValues("Set-Cookie")).as("no session cookie: %s", r)
                    .noneMatch(c -> c.startsWith("JSESSIONID"));
        }
    }

    @Test
    void theClientsRequestIdIsNeverUsed() {
        Res r = api.get("/me").header("X-Request-Id", "attacker-chosen-id").send();
        assertThat(r.header("X-Request-Id").orElse("")).matches(UUID_SHAPE).isNotEqualTo("attacker-chosen-id");
        assertThat(r.field("requestId")).isEqualTo(r.header("X-Request-Id").orElseThrow());
    }

    @Test
    void foreignOriginsGetNoCorsGrant() {
        Session s = newCustomer();
        Res preflight = api.request("OPTIONS", "/accounts").origin(EVIL)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,content-type").send();
        assertThat(preflight.header("Access-Control-Allow-Origin")).as("%s", preflight).isEmpty();
        assertThat(preflight.header("Access-Control-Allow-Credentials")).isEmpty();
        Res read = api.get("/accounts").as(s).origin(EVIL).send();
        assertThat(read.header("Access-Control-Allow-Origin")).isEmpty();
        assertThat(read.header("Access-Control-Allow-Credentials")).isEmpty();
    }

    @Test
    void bodiesOverSixteenKilobytesAreRefused() throws Exception {
        String big = "{\"email\":\"a@example.org\",\"password\":\"" + "x".repeat(20_000) + "\"}";
        Res declared = api.post("/auth/login").json(big).send();
        assertThat(declared.status()).as("%s", declared).isEqualTo(413);
        assertThat(declared.code()).isEqualTo("PAYLOAD_TOO_LARGE");

        Session s = newCustomer();
        Res signedIn = api.post("/payees").as(s).json("{\"name\":\"" + "y".repeat(20_000) + "\"}").send();
        assertThat(signedIn.status()).as("%s", signedIn).isEqualTo(413);

        // No Content-Length: the body is streamed in chunks and cut off at the cap.
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        byte[] bytes = big.getBytes(StandardCharsets.UTF_8);
        HttpRequest chunked = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + serverPort + "/api/v1/auth/login"))
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))).build();
        HttpResponse<String> r = http.send(chunked, HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as("chunked: %s", r.body()).isIn(400, 413);
    }

    @Test
    void malformedInputGets400WithoutInternals() {
        Session s = newCustomer();
        List<Res> bad = List.of(
                api.post("/auth/login").json("{not json").send(),
                api.post("/auth/login").json("{\"email\":[\"a\"],\"password\":{}}").send(),
                api.post("/auth/login").json("[".repeat(3000) + "]".repeat(3000)).send(),
                api.post("/auth/login").body("email=a&password=b", "application/x-www-form-urlencoded").send(),
                api.post("/auth/login").body("hello", "text/plain").send(),
                api.post("/transfers").as(s).idempotencyKey(idempotencyKey()).stepUp("x".repeat(43))
                        .json("{\"amount\": 1e400000, \"mode\": \"IMPS\"}").send(),
                api.post("/transfers").as(s).idempotencyKey(idempotencyKey())
                        .json("{\"amount\": \"NaN\", \"mode\": \"IMPS\"}").send(),
                api.put("/me/profile").as(s).json("{\"dob\": \"31-31-9999\"}").send(),
                api.get("/admin/users?q=example").as(signIn(ADMIN_EMAIL, ADMIN_PASSWORD))
                        .header("Content-Type", "application/json").send());
        for (Res r : bad.subList(0, bad.size() - 1)) {
            assertThat(r.status()).as("%s", r).isBetween(400, 415);
            assertNoInternals(r);
        }
        assertThat(bad.get(bad.size() - 1).status()).as("a GET with a stray Content-Type still works").isEqualTo(200);
    }

    @Test
    void oddMethodsAreRefused() {
        Session s = newCustomer();
        Res trace = api.request("TRACE", "/me").as(s).send();
        assertThat(trace.status()).as("%s", trace).isIn(403, 405, 400);
        assertThat(trace.text()).doesNotContain(s.accessToken());
        Res wrong = api.delete("/accounts").as(s).send();
        assertThat(wrong.status()).as("%s", wrong).isEqualTo(405);
        assertNoInternals(wrong);
        Res unmapped = api.get("/nothing-here").as(s).send();
        assertThat(unmapped.status()).isEqualTo(404);
        assertNoInternals(unmapped);
    }

    @Test
    void errorsHaveOneShapeWhateverTheStatus() {
        Session s = newCustomer();
        Session admin = signIn(ADMIN_EMAIL, ADMIN_PASSWORD);
        List<Res> errors = List.of(api.get("/me").send(), api.get("/accounts").as(admin).send(),
                api.get("/nothing-here").as(s).send(), api.delete("/accounts").as(s).send(),
                api.post("/auth/login").json("{}").send(),
                api.post("/transfers").as(s).json(Map.of("amount", 1)).send());
        for (Res r : errors) {
            assertThat(r.header("Content-Type").orElse("")).as("%s", r).startsWith("application/json");
            assertThat(r.code()).as("code in %s", r).isNotBlank().matches("[A-Z_]+");
            assertThat(r.field("message")).as("message in %s", r).isNotBlank();
            assertThat(r.field("requestId")).as("%s", r).isEqualTo(r.header("X-Request-Id").orElseThrow());
            assertNoInternals(r);
        }
    }

    @Test
    void anAccessTokenInTheQueryStringIsIgnored() {
        Session s = newCustomer();
        assertThat(api.get("/me?access_token=" + s.accessToken()).send().status()).isEqualTo(401);
        Res form = api.post("/me/mpin/verify").body("access_token=" + s.accessToken(),
                "application/x-www-form-urlencoded").send();
        assertThat(form.status()).isEqualTo(401);
    }

    @Test
    void aForwardedForHeaderDoesNotChangeTheRecordedIp() {
        String email = newCustomer().email();
        Res login = api.post("/auth/login").header("X-Forwarded-For", "203.0.113.77")
                .json(Map.of("email", email, "password", PASSWORD)).send();
        Res verify = api.post("/auth/otp/verify").header("X-Forwarded-For", "203.0.113.77")
                .json(Map.of("challengeId", login.field("challengeId"), "otp", login.field("devOtp"))).send();
        assertThat(verify.status()).isEqualTo(200);
        String sid = AuthIntegrationTest.sessionIdOf(new Session(null, email, PASSWORD, verify.field("accessToken"), ""));
        String ip = jdbc.sql("SELECT ip FROM sessions WHERE id = :id").param("id", sid).query(String.class).single();
        assertThat(ip).isNotEqualTo("203.0.113.77").isIn("127.0.0.1", "0:0:0:0:0:0:0:1", "::1");
    }

    @Test
    void theRefreshCookieOnlyWorksOnTheAuthEndpoints() {
        Session s = newCustomer();
        Res api1 = api.get("/accounts").refreshCookie(s.refreshCookie()).send();
        assertThat(api1.status()).as("the cookie is not an API credential").isEqualTo(401);
        Res bearer = api.post("/auth/refresh").csrf().origin(Api.APP_ORIGIN).bearer(s.accessToken()).send();
        assertThat(bearer.status()).as("nor is the access token a refresh credential").isEqualTo(401);
    }

    private static void assertNoInternals(Res r) {
        assertThat(r.text()).as("%s", r)
                .doesNotContain("Exception").doesNotContain("exception")
                .doesNotContain("at com.").doesNotContain("org.springframework").doesNotContain("java.")
                .doesNotContain("tools.jackson").doesNotContain("hibernate").doesNotContainIgnoringCase("sql")
                .doesNotContain("\"trace\"");
    }
}
