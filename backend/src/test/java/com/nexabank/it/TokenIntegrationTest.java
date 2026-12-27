package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * Forged and altered access tokens. Tokens signed with the real test key prove the server checks
 * more than the signature: the session must be live and belong to the token's subject.
 */
class TokenIntegrationTest extends IntegrationTestBase {

    /** nexa.jwt.secret in application-test.yml. */
    private static final byte[] TEST_KEY = Base64.getDecoder().decode("VEVTVC1PTkxZLW5leGFiYW5rLWp3dC1rZXktMDAwMDE=");
    private static final byte[] OTHER_KEY = "an-attacker-chosen-key-of-32-byte".getBytes(StandardCharsets.US_ASCII);

    @Test
    void noOrMalformedTokensGet401WithTheErrorShape() {
        Res none = api.get("/me").send();
        assertThat(none.status()).isEqualTo(401);
        assertThat(none.code()).isNotBlank();
        assertThat(none.field("requestId")).isNotBlank();
        assertThat(api.get("/me").bearer("not-a-jwt").send().status()).isEqualTo(401);
        assertThat(api.get("/me").header("Authorization", "Basic dXNlcjpwYXNz").send().status()).isEqualTo(401);
    }

    @Test
    void theRealTokenWorks() {
        Session s = newCustomer();
        assertThat(api.get("/me").as(s).send().status()).isEqualTo(200);
        assertThat(api.get("/me").bearer(forge(s, TEST_KEY, b -> { })).send().status())
                .as("a token built like the server's, as a control").isEqualTo(200);
    }

    @Test
    void anUnsignedTokenIsRefused() {
        Session s = newCustomer();
        String[] parts = s.accessToken().split("\\.");
        String header = b64("{\"alg\":\"none\",\"typ\":\"at+jwt\"}");
        assertThat(api.get("/me").bearer(header + "." + parts[1] + ".").send().status()).isEqualTo(401);
    }

    @Test
    void aTokenSignedWithAnotherKeyIsRefused() {
        Session s = newCustomer();
        assertThat(api.get("/me").bearer(forge(s, OTHER_KEY, b -> { })).send().status()).isEqualTo(401);
    }

    @Test
    void anEditedPayloadBreaksTheSignature() {
        Session a = newCustomer();
        Session b = newCustomer();
        String[] parts = a.accessToken().split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace(a.userId(), b.userId());
        assertThat(api.get("/me").bearer(parts[0] + "." + b64(payload) + "." + parts[2]).send().status())
                .isEqualTo(401);
    }

    @Test
    void aValidSignatureIsNotEnoughWithoutALiveSessionOfThatUser() {
        Session a = newCustomer();
        Session b = newCustomer();
        // A's session id with B's user id: refused, the session belongs to A.
        assertThat(api.get("/me").bearer(forge(a, TEST_KEY, c -> c.subject(b.userId()))).send().status())
                .isEqualTo(401);
        // A session id that doesn't exist.
        assertThat(api.get("/me").bearer(forge(a, TEST_KEY, c -> c.claim("sid", "ses_00000000000000000000")))
                .send().status()).isEqualTo(401);
        // A real session after sign-out.
        api.post("/auth/logout").csrf().refreshCookie(a.refreshCookie()).send();
        assertThat(api.get("/me").bearer(forge(a, TEST_KEY, c -> { })).send().status()).isEqualTo(401);
    }

    @Test
    void wrongIssuerAudienceTypeOrLifetimeIsRefused() {
        Session s = newCustomer();
        assertThat(status(forge(s, TEST_KEY, c -> c.issuer("someone-else")))).as("issuer").isEqualTo(401);
        assertThat(status(forge(s, TEST_KEY, c -> c.audience("another-app")))).as("audience").isEqualTo(401);
        Instant now = clock.instant();
        assertThat(status(forge(s, TEST_KEY, c -> c.expirationTime(Date.from(now.plusSeconds(86_400))))))
                .as("a day-long token").isEqualTo(401);
        assertThat(status(forge(s, TEST_KEY, c -> c.issueTime(Date.from(now.minusSeconds(3600)))
                .expirationTime(Date.from(now.minusSeconds(2700)))))).as("expired").isEqualTo(401);
        assertThat(status(sign(claims(s, c -> { }), TEST_KEY, JWSAlgorithm.HS256, JOSEObjectType.JWT)))
                .as("typ JWT instead of at+jwt").isEqualTo(401);
        assertThat(status(sign(claims(s, c -> { }), longKey(), JWSAlgorithm.HS512, new JOSEObjectType("at+jwt"))))
                .as("HS512").isEqualTo(401);
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private int status(String token) {
        return api.get("/me").bearer(token).send().status();
    }

    private String forge(Session s, byte[] key, Consumer<JWTClaimsSet.Builder> edit) {
        return sign(claims(s, edit), key, JWSAlgorithm.HS256, new JOSEObjectType("at+jwt"));
    }

    private JWTClaimsSet claims(Session s, Consumer<JWTClaimsSet.Builder> edit) {
        Instant now = clock.instant();
        JWTClaimsSet.Builder c = new JWTClaimsSet.Builder().issuer("nexabank").audience("nexabank-web")
                .subject(s.userId()).claim("sid", AuthIntegrationTest.sessionIdOf(s))
                .jwtID(UUID.randomUUID().toString()).issueTime(Date.from(now)).notBeforeTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)));
        edit.accept(c);
        return c.build();
    }

    private static String sign(JWTClaimsSet claims, byte[] key, JWSAlgorithm alg, JOSEObjectType type) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(alg).type(type).build(), claims);
            jwt.sign(new MACSigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] longKey() {
        byte[] k = new byte[64];
        System.arraycopy(TEST_KEY, 0, k, 0, 32);
        System.arraycopy(TEST_KEY, 0, k, 32, 32);
        return k;
    }

    private static String b64(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
