package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.nexabank.audit.AuditActions;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

/**
 * The audit log records what happened, no more and no less: refusals are kept even though the
 * request that caused them rolls back, a payment that failed leaves no success row, and no
 * credential ever reaches the log.
 */
class AuditTrailIntegrationTest extends IntegrationTestBase {

    @Test
    void aWrongPasswordIsLoggedWithTheRequestAndNotThePassword() {
        Session s = newCustomer();
        Res r = api.post("/auth/login").json(Map.of("email", s.email(), "password", "Guess#Number2027")).send();
        assertThat(r.status()).isEqualTo(400);
        String requestId = r.header("X-Request-Id").orElseThrow();
        Map<String, Object> row = jdbc.sql("SELECT * FROM audit_log WHERE request_id = :rid").param("rid", requestId)
                .query().singleRow();
        assertThat(row.get("action")).isEqualTo(AuditActions.LOGIN_PASSWORD);
        assertThat(row.get("outcome")).isEqualTo("FAILURE");
        assertThat(row.get("subject_user_id")).isEqualTo(s.userId());
        assertThat(row.get("ip")).isNotNull();
        assertThat(String.valueOf(row.get("details"))).doesNotContain("Guess#Number2027");
    }

    @Test
    void refusedStepUpsAndWrongMpinsAreKeptThoughTheRequestFails() {
        Session s = newCustomer();
        String account = primaryAccount(s).path("id").asString();
        String payee = snapshot(s).path("payees").get(0).path("id").asString();
        Res refused = api.post("/transfers").as(s).idempotencyKey(idempotencyKey())
                .json(Map.of("fromAccountId", account, "amount", 10, "mode", "IMPS", "payeeId", payee)).send();
        assertThat(refused.status()).isEqualTo(403);
        assertThat(count(s.userId(), AuditActions.STEP_UP_REFUSED, "DENIED")).isEqualTo(1);
        assertThat(count(s.userId(), AuditActions.TRANSFER, "SUCCESS")).isZero();

        Res wrong = api.post("/me/mpin/verify").as(s).json(Map.of("mpin", "8642", "purpose", "PAYMENT")).send();
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(count(s.userId(), AuditActions.MPIN_VERIFY, "FAILURE")).isEqualTo(1);
    }

    @Test
    void onlyPaymentsThatHappenedAreLoggedAsDone() {
        Session s = newCustomer();
        String account = primaryAccount(s).path("id").asString();
        String payee = snapshot(s).path("payees").get(0).path("id").asString();
        Map<String, Object> body = Map.of("fromAccountId", account, "amount", 250, "mode", "IMPS", "payeeId", payee);

        Res ok = api.post("/transfers").as(s).stepUp(stepUp(s, "PAYMENT")).idempotencyKey(idempotencyKey())
                .json(body).send();
        assertThat(ok.status()).isEqualTo(200);
        String txn = ok.json().path("transaction").path("id").asString();
        List<String> details = jdbc.sql("SELECT details FROM audit_log WHERE subject_user_id = :u AND action = :a")
                .param("u", s.userId()).param("a", AuditActions.TRANSFER).query(String.class).list();
        assertThat(details).hasSize(1);
        assertThat(details.get(0)).contains(txn).contains("amount=250.00");

        jdbc.sql("UPDATE accounts SET balance = 1.00 WHERE id = :id").param("id", account).update();
        Res poor = api.post("/transfers").as(s).stepUp(stepUp(s, "PAYMENT")).idempotencyKey(idempotencyKey())
                .json(body).send();
        assertThat(poor.code()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(count(s.userId(), AuditActions.TRANSFER, "SUCCESS")).as("the failed one rolled back").isEqualTo(1);
    }

    @Test
    void noCredentialEverReachesTheLog() {
        Session s = newCustomer();
        Session second = signInAgain(s);
        String stepUp = stepUp(second, "CARD_REVEAL");
        String card = snapshot(second).path("cards").get(0).path("id").asString();
        Res revealed = api.post("/cards/" + card + "/reveal").as(second).stepUp(stepUp).send();
        assertThat(revealed.status()).isEqualTo(200);
        String number = revealed.field("number").replace(" ", "");
        String cvv = revealed.field("cvv");
        api.put("/me/mpin").as(second).json(Map.of("currentMpin", MPIN, "newMpin", "3819")).send();
        api.put("/me/password").as(second)
                .json(Map.of("currentPassword", PASSWORD, "newPassword", "Saffron#Delta2028!")).send();
        api.post("/auth/login").json(Map.of("email", s.email(), "password", "Wrong#Guess2027")).send();

        List<String> rows = jdbc.sql("SELECT CONCAT_WS('|', action, outcome, COALESCE(details, ''), "
                + "COALESCE(user_agent, '')) FROM audit_log WHERE subject_user_id = :u OR actor_user_id = :u")
                .param("u", s.userId()).query(String.class).list();
        assertThat(rows).hasSizeGreaterThan(5);
        for (String secret : List.of(PASSWORD, "Saffron#Delta2028!", "Wrong#Guess2027", stepUp, number,
                s.accessToken(), s.refreshCookie(), second.accessToken(), second.refreshCookie())) {
            assertThat(rows).as("a credential in the audit log").noneMatch(r -> r.replace(" ", "").contains(secret));
        }
        // Short secrets only as whole words, so a random id that happens to hold the digits doesn't count.
        for (String pin : List.of(MPIN, "3819", cvv)) {
            Pattern word = Pattern.compile("\\b" + pin + "\\b");
            assertThat(rows).as("PIN or CVV %s in the audit log", pin).noneMatch(r -> word.matcher(r).find());
        }
    }

    private int count(String userId, String action, String outcome) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE subject_user_id = :u AND action = :a AND outcome = :o")
                .param("u", userId).param("a", action).param("o", outcome).query(Integer.class).single();
    }
}
