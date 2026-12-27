package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nexabank.audit.AuditActions;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

/** Sign-in, one-time codes, lockout, refresh-token rotation, sign-out and the account's devices. */
class AuthIntegrationTest extends IntegrationTestBase {

    // ---- password and OTP -------------------------------------------------------------------------

    @Test
    void unknownEmailAndWrongPasswordGetTheSameAnswer() {
        Session s = newCustomer();
        Res unknown = api.post("/auth/login").json(Map.of("email", uniqueEmail(), "password", PASSWORD)).send();
        Res wrong = api.post("/auth/login").json(Map.of("email", s.email(), "password", "Wrong#Pass2027")).send();

        assertThat(unknown.status()).as("%s", unknown).isEqualTo(400);
        assertThat(wrong.status()).as("%s", wrong).isEqualTo(400);
        assertThat(unknown.code()).isEqualTo("BAD_CREDENTIALS").isEqualTo(wrong.code());
        assertThat(unknown.field("message")).isEqualTo(wrong.field("message"));
    }

    @Test
    void fiveWrongPasswordsLockSignInForFifteenMinutes() {
        Session s = newCustomer();
        for (int i = 0; i < 5; i++) {
            Res r = api.post("/auth/login").json(Map.of("email", s.email(), "password", "Wrong#Pass2027")).send();
            assertThat(r.status()).as("attempt %d: %s", i + 1, r).isIn(400, 423);
        }
        Res locked = api.post("/auth/login").json(Map.of("email", s.email(), "password", PASSWORD)).send();
        assertThat(locked.status()).as("right password while locked: %s", locked).isEqualTo(423);
        assertThat(locked.code()).isEqualTo("ACCOUNT_LOCKED");
        assertThat(locked.header("Retry-After")).isPresent();
        assertThat(locked.field("devOtp")).isNull();

        clock.advance(Duration.ofMinutes(16));
        Res after = api.post("/auth/login").json(Map.of("email", s.email(), "password", PASSWORD)).send();
        assertThat(after.status()).as("after the lockout: %s", after).isEqualTo(200);
    }

    /**
     * Wrong codes count as failed sign-ins: the fifth burns the challenge and also starts the
     * 15-minute sign-in lockout, so a stolen password can't be paired with code guessing.
     */
    @Test
    void wrongCodesBurnTheChallengeAndLockSignIn() {
        Session s = newCustomer();
        Res login = api.post("/auth/login").json(Map.of("email", s.email(), "password", PASSWORD)).send();
        String challenge = login.field("challengeId");
        String code = login.field("devOtp");
        String wrongCode = code.equals("000000") ? "111111" : "000000";

        for (int left = 4; left >= 1; left--) {
            Res r = api.post("/auth/otp/verify").json(Map.of("challengeId", challenge, "otp", wrongCode)).send();
            assertThat(r.status()).as("%s", r).isEqualTo(422);
            assertThat(r.code()).isEqualTo("OTP_INVALID");
            assertThat(r.json().path("attemptsLeft").asInt()).isEqualTo(left);
        }
        Res fifth = api.post("/auth/otp/verify").json(Map.of("challengeId", challenge, "otp", wrongCode)).send();
        assertThat(fifth.status()).as("fifth wrong code: %s", fifth).isIn(422, 423);

        Res right = api.post("/auth/otp/verify").json(Map.of("challengeId", challenge, "otp", code)).send();
        assertThat(right.status()).as("the right code after 5 wrong ones: %s", right).isNotEqualTo(200);
        assertThat(right.refreshCookie()).isEmpty();
        Res relogin = api.post("/auth/login").json(Map.of("email", s.email(), "password", PASSWORD)).send();
        assertThat(relogin.status()).as("sign-in right after: %s", relogin).isEqualTo(423);
    }

    @Test
    void codesExpireAfterFiveMinutes() {
        Session s = newCustomer();
        Res login = api.post("/auth/login").json(Map.of("email", s.email(), "password", PASSWORD)).send();
        clock.advance(Duration.ofMinutes(5).plusSeconds(5));
        Res r = api.post("/auth/otp/verify")
                .json(Map.of("challengeId", login.field("challengeId"), "otp", login.field("devOtp"))).send();
        assertThat(r.status()).as("%s", r).isEqualTo(400);
        assertThat(r.code()).isEqualTo("OTP_EXPIRED");
    }

    @Test
    void aCodeSignsInOnce() {
        Session s = newCustomer();
        Res login = api.post("/auth/login").json(Map.of("email", s.email(), "password", PASSWORD)).send();
        Map<String, String> body = Map.of("challengeId", login.field("challengeId"), "otp", login.field("devOtp"));
        assertThat(api.post("/auth/otp/verify").json(body).send().status()).isEqualTo(200);
        Res again = api.post("/auth/otp/verify").json(body).send();
        assertThat(again.status()).as("the same code again: %s", again).isIn(400, 422);
        assertThat(again.field("accessToken")).isNull();
    }

    @Test
    void signInFromAForeignOriginIsRefused() {
        Session s = newCustomer();
        Res r = api.post("/auth/login").origin("https://evil.example")
                .json(Map.of("email", s.email(), "password", PASSWORD)).send();
        assertThat(r.status()).as("%s", r).isEqualTo(403);
        assertThat(r.code()).isEqualTo("CSRF_CHECK_FAILED");
        assertThat(api.post("/auth/login").origin(Api.APP_ORIGIN)
                .json(Map.of("email", s.email(), "password", PASSWORD)).send().status()).isEqualTo(200);
    }

    @Test
    void lockedOrDisabledCustomersCannotSignIn() {
        Session s = newCustomer();
        jdbc.sql("UPDATE users SET status = 'DISABLED' WHERE id = :id").param("id", s.userId()).update();
        Res r = api.post("/auth/login").json(Map.of("email", s.email(), "password", PASSWORD)).send();
        assertThat(r.status()).as("%s", r).isEqualTo(403);
        assertThat(r.code()).isEqualTo("ACCOUNT_DISABLED");
        assertThat(api.get("/me").as(s).send().status()).as("their live token dies too").isEqualTo(401);
    }

    // ---- refresh cookie ---------------------------------------------------------------------------

    @Test
    void theRefreshCookieIsHttpOnlyStrictAndScopedToAuth() {
        Res r = registerResponse();
        String cookie = r.refreshSetCookie().orElseThrow();
        assertThat(cookie).contains("HttpOnly").contains("SameSite=Strict").contains("Path=/api/v1/auth");
        assertThat(r.json().has("refreshToken")).as("never in the body").isFalse();
    }

    @Test
    void refreshRotatesTheCookieAndAReplayedOneEndsTheSession() {
        Session s = newCustomer();
        Res first = refresh(s.refreshCookie());
        assertThat(first.status()).as("%s", first).isEqualTo(200);
        String next = first.refreshCookie().orElseThrow();
        assertThat(next).isNotEqualTo(s.refreshCookie());
        String newAccess = first.field("accessToken");
        assertThat(api.get("/me").bearer(newAccess).send().status()).isEqualTo(200);

        clock.advance(Duration.ofSeconds(25)); // past the 20 s two-tab grace
        Res replay = refresh(s.refreshCookie());
        assertThat(replay.status()).as("old cookie replayed: %s", replay).isEqualTo(401);
        assertThat(replay.code()).isEqualTo("SESSION_EXPIRED");

        assertThat(refresh(next).status()).as("the session is gone: the newest cookie too").isEqualTo(401);
        assertThat(api.get("/me").bearer(newAccess).send().status()).as("and its access token").isEqualTo(401);
        assertThat(audit(s.userId(), AuditActions.REFRESH_REUSE)).isPositive();
    }

    @Test
    void twoTabsRefreshingAtOnceKeepTheSession() {
        Session s = newCustomer();
        Res a = refresh(s.refreshCookie());
        Res b = refresh(s.refreshCookie());
        assertThat(a.status()).isEqualTo(200);
        assertThat(b.status()).as("second tab inside the grace: %s", b).isEqualTo(200);
        assertThat(b.refreshCookie()).as("the second tab keeps the new cookie the first got").isEmpty();
        assertThat(refresh(a.refreshCookie().orElseThrow()).status()).isEqualTo(200);
    }

    /**
     * The grace is for one browser's tabs only. A thief who copied the cookie and refreshed
     * first doesn't get to hide behind it: the real browser's refresh a moment later comes from
     * another user agent, and that ends the session for both.
     */
    @Test
    void aReplacedCookieFromAnotherBrowserEndsTheSessionEvenInsideTheGrace() {
        Session s = newCustomer();
        Res thief = api.post("/auth/refresh").csrf().header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) Firefox/140.0")
                .refreshCookie(s.refreshCookie()).send();
        assertThat(thief.status()).as("%s", thief).isEqualTo(200);
        String thiefCookie = thief.refreshCookie().orElseThrow();

        Res owner = refresh(s.refreshCookie());
        assertThat(owner.status()).as("the owner, a moment later: %s", owner).isEqualTo(401);
        assertThat(refresh(thiefCookie).status()).as("the thief's new cookie is dead too").isEqualTo(401);
        assertThat(api.get("/me").bearer(thief.field("accessToken")).send().status()).isEqualTo(401);
        assertThat(audit(s.userId(), AuditActions.REFRESH_REUSE)).isPositive();
    }

    @Test
    void refreshNeedsTheCsrfHeaderAndTheAppOrigin() {
        Session s = newCustomer();
        Res noHeader = api.post("/auth/refresh").refreshCookie(s.refreshCookie()).send();
        assertThat(noHeader.status()).as("%s", noHeader).isEqualTo(403);
        assertThat(noHeader.code()).isEqualTo("CSRF_CHECK_FAILED");
        Res foreign = api.post("/auth/refresh").csrf().origin("https://evil.example")
                .refreshCookie(s.refreshCookie()).send();
        assertThat(foreign.status()).as("%s", foreign).isEqualTo(403);
        assertThat(refresh(s.refreshCookie()).status()).as("the cookie still works").isEqualTo(200);
    }

    @Test
    void anAccessTokenLastsFifteenMinutesAndTheSessionIdlesOutAfterThirty() {
        Session s = newCustomer();
        clock.advance(Duration.ofMinutes(16));
        assertThat(api.get("/me").as(s).send().status()).as("expired access token").isEqualTo(401);
        Res r = refresh(s.refreshCookie());
        assertThat(r.status()).as("refresh inside the idle window: %s", r).isEqualTo(200);

        clock.advance(Duration.ofMinutes(31));
        assertThat(refresh(r.refreshCookie().orElseThrow()).status()).as("idle for 31 minutes").isEqualTo(401);
    }

    // ---- sign-out, password change, devices ----------------------------------------------------------

    @Test
    void signOutEndsTheSessionAndClearsTheCookie() {
        Session s = newCustomer();
        Res r = api.post("/auth/logout").csrf().refreshCookie(s.refreshCookie()).send();
        assertThat(r.status()).as("%s", r).isEqualTo(204);
        assertThat(r.refreshSetCookie().orElseThrow()).contains("Max-Age=0");
        assertThat(api.get("/me").as(s).send().status()).as("access token after sign-out").isEqualTo(401);
        assertThat(refresh(s.refreshCookie()).status()).as("cookie after sign-out").isEqualTo(401);
    }

    @Test
    void changingThePasswordEndsEveryOtherSession() {
        Session here = newCustomer();
        Session other = signInAgain(here);
        String newPassword = "Saffron#Delta2028!";

        Res wrong = api.put("/me/password").as(here)
                .json(Map.of("currentPassword", "Wrong#Pass2027", "newPassword", newPassword)).send();
        assertThat(wrong.status()).as("%s", wrong).isEqualTo(422);
        assertThat(wrong.code()).isEqualTo("PASSWORD_INVALID");

        Res r = api.put("/me/password").as(here)
                .json(Map.of("currentPassword", PASSWORD, "newPassword", newPassword)).send();
        assertThat(r.status()).as("%s", r).isEqualTo(204);
        assertThat(api.get("/me").as(other).send().status()).as("the other device").isEqualTo(401);
        assertThat(refresh(other.refreshCookie()).status()).isEqualTo(401);
        assertThat(api.get("/me").as(here).send().status()).as("this device stays signed in").isEqualTo(200);

        assertThat(api.post("/auth/login").json(Map.of("email", here.email(), "password", PASSWORD)).send().status())
                .as("old password").isEqualTo(400);
        signIn(here.email(), newPassword);
    }

    @Test
    void aCustomerSeesAndEndsOnlyTheirOwnDevices() {
        Session here = newCustomer();
        Session phone = signInAgain(here);
        Session stranger = newCustomer();

        Res list = api.get("/me/sessions").as(here).send();
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.json().size()).as("registration's session and the second sign-in").isEqualTo(2);
        assertThat(list.json().values().stream().filter(n -> n.path("current").asBoolean()).count()).isEqualTo(1);

        String strangersSession = sessionIdOf(stranger);
        assertThat(api.delete("/me/sessions/" + strangersSession).as(here).send().status())
                .as("someone else's session").isEqualTo(404);
        assertThat(api.get("/me").as(stranger).send().status()).isEqualTo(200);

        String phoneSession = sessionIdOf(phone);
        assertThat(api.delete("/me/sessions/" + phoneSession).as(here).send().status()).isEqualTo(204);
        assertThat(api.get("/me").as(phone).send().status()).isEqualTo(401);

        Res others = api.post("/me/sessions/revoke-others").as(here).send();
        assertThat(others.status()).isEqualTo(204);
        assertThat(api.get("/me/sessions").as(here).send().json().size()).isEqualTo(1);
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private Res refresh(String cookie) {
        return api.post("/auth/refresh").csrf().origin(Api.APP_ORIGIN).refreshCookie(cookie).send();
    }

    private Res registerResponse() {
        String email = uniqueEmail();
        Res start = api.post("/auth/register/otp").json(Map.of("firstName", "Ananya", "lastName", "Rao",
                "email", email, "phone", uniquePhone())).send();
        String challenge = start.field("challengeId");
        api.post("/auth/register/verify").json(Map.of("challengeId", challenge, "otp", start.field("devOtp"))).send();
        return api.post("/auth/register").json(Map.of("challengeId", challenge, "password", PASSWORD)).send();
    }

    private int audit(String userId, String action) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE subject_user_id = :u AND action = :a")
                .param("u", userId).param("a", action).query(Integer.class).single();
    }

    /** The session id inside an access token (its {@code sid} claim). */
    static String sessionIdOf(Session s) {
        String payload = s.accessToken().split("\\.")[1];
        String json = new String(java.util.Base64.getUrlDecoder().decode(payload), java.nio.charset.StandardCharsets.UTF_8);
        return Api.JSON.readTree(json).path("sid").asString();
    }
}
