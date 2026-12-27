package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nexabank.audit.AuditActions;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * Paying a saved bill end to end: the full-amount rule, the MPIN step-up, idempotent retries, and
 * that a refused payment changes nothing. Each test works on its own customer's demo billers
 * (BESCOM 2,340 due, Jio Postpaid 699, Tata Play 420, LIC 18,450 ...).
 */
class BillIntegrationTest extends IntegrationTestBase {

    @Test
    void aBillIsPaidOnceAndARetryReplaysTheAnswer() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        JsonNode bescom = biller(s, "BESCOM");
        String billerId = bescom.path("id").asString();
        assertThat(bescom.path("amountDue").decimalValue()).isEqualByComparingTo("2340");
        BigDecimal before = balance(from);
        BigDecimal after = before.subtract(new BigDecimal("2340.00"));
        int alerts = notifications(s, "BESCOM bill paid");
        String key = idempotencyKey();

        Res paid = pay(s, billerId, "2340.00", from, stepUp(s, "PAYMENT"), key);
        assertThat(paid.status()).as("%s", paid).isEqualTo(200);
        assertThat(paid.header("Idempotent-Replayed")).isEmpty();
        JsonNode body = paid.json();
        assertThat(body.path("biller").path("status").asString()).isEqualTo("paid");
        assertThat(body.path("biller").path("amountDue").decimalValue()).isEqualByComparingTo("0");
        assertThat(body.path("account").path("balance").decimalValue()).isEqualByComparingTo(after);
        assertThat(body.path("transaction").path("type").asString()).isEqualTo("debit");
        assertThat(body.path("transaction").path("amount").decimalValue()).isEqualByComparingTo("2340");
        assertThat(absent(body.path("card"))).as("not a card bill: %s", paid).isTrue();

        assertThat(balance(from)).isEqualByComparingTo(after);
        Map<String, Object> row = jdbc.sql("""
                SELECT kind, direction, amount, balance_after, account_id FROM transactions
                WHERE user_id = :u AND related_id = :r
                """).param("u", s.userId()).param("r", billerId).query().singleRow();
        assertThat(row.get("kind")).isEqualTo("BILL_PAYMENT");
        assertThat(row.get("direction")).isEqualTo("debit");
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo("2340");
        assertThat((BigDecimal) row.get("balance_after")).isEqualByComparingTo(after);
        assertThat(row.get("account_id")).isEqualTo(from);
        assertThat(billerRow(billerId).get("status")).isEqualTo("paid");
        assertThat(notifications(s, "BESCOM bill paid")).isEqualTo(alerts + 1);
        assertThat(audits(s, AuditActions.BILL_PAYMENT)).isEqualTo(1);

        // The same key and request again: the stored answer, byte for byte, with no new MPIN.
        Res retry = pay(s, billerId, "2340.00", from, null, key);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        assertThat(retry.header("Idempotent-Replayed")).contains("true");
        assertThat(retry.text()).isEqualTo(paid.text());
        // 2340 and 2340.00 are the same request.
        Res sameAmount = pay(s, billerId, "2340", from, null, key);
        assertThat(sameAmount.status()).as("%s", sameAmount).isEqualTo(200);
        assertThat(sameAmount.header("Idempotent-Replayed")).contains("true");

        // The same key for a different amount, or for another bill, is refused. A paid bill takes
        // any amount, so running either would visibly charge again.
        Res otherAmount = pay(s, billerId, "2000.00", from, stepUp(s, "PAYMENT"), key);
        assertThat(otherAmount.status()).as("%s", otherAmount).isEqualTo(422);
        assertThat(otherAmount.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        String tataPlay = biller(s, "Tata Play").path("id").asString();
        Res otherBill = pay(s, tataPlay, "2340.00", from, stepUp(s, "PAYMENT"), key);
        assertThat(otherBill.status()).as("%s", otherBill).isEqualTo(422);
        assertThat(otherBill.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");

        assertThat(balance(from)).as("money moved once").isEqualByComparingTo(after);
        assertThat(entries(s, billerId)).isEqualTo(1);
        assertThat(entries(s, tataPlay)).isZero();
        assertThat(notifications(s, "BESCOM bill paid")).isEqualTo(alerts + 1);
        assertThat(audits(s, AuditActions.BILL_PAYMENT)).isEqualTo(1);
    }

    @Test
    void aFixedBillIsNotPaidInPartAndTheRefusalFreesTheKeyButNotTheToken() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String billerId = biller(s, "BESCOM").path("id").asString();
        BigDecimal before = balance(from);
        String key = idempotencyKey();
        String token = stepUp(s, "PAYMENT");

        Res part = pay(s, billerId, "1000.00", from, token, key);
        assertThat(part.status()).as("%s", part).isEqualTo(422);
        assertThat(part.code()).isEqualTo("BILL_AMOUNT");
        assertThat(part.field("message")).isEqualTo("Pay the full amount due on this bill.");
        assertThat(balance(from)).isEqualByComparingTo(before);
        Map<String, Object> biller = billerRow(billerId);
        assertThat(biller.get("status")).isEqualTo("due");
        assertThat((BigDecimal) biller.get("amount_due")).isEqualByComparingTo("2340");
        assertThat(entries(s, billerId)).isZero();
        assertThat(keyRows(s, key)).as("a failure releases the key").isZero();

        // The token was spent on the refused payment.
        Res spent = pay(s, billerId, "2340.00", from, token, key);
        assertThat(spent.status()).as("%s", spent).isEqualTo(403);
        assertThat(spent.code()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(balance(from)).isEqualByComparingTo(before);

        // The released key runs the corrected request for real.
        Res full = pay(s, billerId, "2340.00", from, stepUp(s, "PAYMENT"), key);
        assertThat(full.status()).as("%s", full).isEqualTo(200);
        assertThat(full.header("Idempotent-Replayed")).isEmpty();
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("2340.00")));
        assertThat(entries(s, billerId)).isEqualTo(1);
    }

    @Test
    void aMobileBillTakesAnyAmount() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        JsonNode jio = biller(s, "Jio Postpaid");
        assertThat(jio.path("amountDue").decimalValue()).isEqualByComparingTo("699");
        BigDecimal before = balance(from);

        Res paid = pay(s, jio.path("id").asString(), "100.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(paid.status()).as("%s", paid).isEqualTo(200);
        assertThat(paid.json().path("biller").path("status").asString()).isEqualTo("paid");
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("100.00")));
    }

    @Test
    void aBadRequestIsRefusedBeforeTheTokenOrTheKeyIsUsed() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String billerId = biller(s, "BESCOM").path("id").asString();
        BigDecimal before = balance(from);
        String key = idempotencyKey();
        String token = stepUp(s, "PAYMENT");

        for (String amount : new String[] { "0", "-5", "10.005", "200000.01" }) {
            Res bad = pay(s, billerId, amount, from, token, key);
            assertThat(bad.status()).as("amount %s: %s", amount, bad).isEqualTo(400);
            assertThat(bad.json().path("fields").has("amount")).as("%s", bad).isTrue();
        }
        Map<String, Object> noAccount = new HashMap<>();
        noAccount.put("amount", new BigDecimal("2340.00"));
        Res bad = api.post("/bills/" + billerId + "/pay").as(s).stepUp(token).idempotencyKey(key).json(noAccount)
                .send();
        assertThat(bad.status()).as("%s", bad).isEqualTo(400);
        assertThat(bad.json().path("fields").has("fromAccountId")).as("%s", bad).isTrue();
        assertThat(keyRows(s, key)).as("no key stored for a refused request").isZero();
        assertThat(balance(from)).isEqualByComparingTo(before);

        // Neither the token nor the key was used up.
        Res ok = pay(s, billerId, "2340.00", from, token, key);
        assertThat(ok.status()).as("%s", ok).isEqualTo(200);
        assertThat(ok.header("Idempotent-Replayed")).isEmpty();
    }

    @Test
    void withoutAStepUpNothingIsPaidAndTheKeyStaysFree() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String billerId = biller(s, "BESCOM").path("id").asString();
        BigDecimal before = balance(from);
        String key = idempotencyKey();

        Res none = pay(s, billerId, "2340.00", from, null, key);
        assertThat(none.status()).as("%s", none).isEqualTo(403);
        assertThat(none.code()).isEqualTo("STEP_UP_REQUIRED");
        Res forged = pay(s, billerId, "2340.00", from, "not-a-real-token", key);
        assertThat(forged.status()).as("%s", forged).isEqualTo(403);
        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat(billerRow(billerId).get("status")).isEqualTo("due");
        assertThat(keyRows(s, key)).isZero();

        Res ok = pay(s, billerId, "2340.00", from, stepUp(s, "PAYMENT"), key);
        assertThat(ok.status()).as("%s", ok).isEqualTo(200);
        assertThat(ok.header("Idempotent-Replayed")).isEmpty();
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("2340.00")));
    }

    @Test
    void aShortBalanceOrAFixedDepositPaysNothing() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String lic = biller(s, "LIC of India").path("id").asString();
        jdbc.sql("UPDATE accounts SET balance = 100.00 WHERE id = :id").param("id", from).update();
        String key = idempotencyKey();
        int notificationsBefore = allNotifications(s);

        Res poor = pay(s, lic, "18450.00", from, stepUp(s, "PAYMENT"), key);
        assertThat(poor.status()).as("%s", poor).isEqualTo(422);
        assertThat(poor.code()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(balance(from)).isEqualByComparingTo("100.00");
        Map<String, Object> biller = billerRow(lic);
        assertThat(biller.get("status")).as("rolled back").isNotEqualTo("paid");
        assertThat((BigDecimal) biller.get("amount_due")).isEqualByComparingTo("18450");
        assertThat(entries(s, lic)).isZero();
        assertThat(allNotifications(s)).as("no alert for a refused payment").isEqualTo(notificationsBefore);
        assertThat(keyRows(s, key)).isZero();

        String fd = accountOfType(s, "fixed-deposit").path("id").asString();
        BigDecimal fdBefore = balance(fd);
        Res fromFd = pay(s, lic, "18450.00", fd, stepUp(s, "PAYMENT"), key);
        assertThat(fromFd.status()).as("%s", fromFd).isEqualTo(422);
        assertThat(fromFd.code()).isEqualTo("ACCOUNT_NOT_ELIGIBLE");
        assertThat(balance(fd)).isEqualByComparingTo(fdBefore);
        assertThat(entries(s, lic)).isZero();

        // With the money back, the same key pays.
        jdbc.sql("UPDATE accounts SET balance = 20000.00 WHERE id = :id").param("id", from).update();
        Res ok = pay(s, lic, "18450.00", from, stepUp(s, "PAYMENT"), key);
        assertThat(ok.status()).as("%s", ok).isEqualTo(200);
        assertThat(balance(from)).isEqualByComparingTo("1550.00");
    }

    @Test
    void anotherCustomersBillerOrAccountIsNotFound() {
        Session a = newCustomer();
        Session b = newCustomer();
        String aFrom = primaryAccount(a).path("id").asString();
        String bFrom = primaryAccount(b).path("id").asString();
        String aBill = biller(a, "BESCOM").path("id").asString();
        String bBill = biller(b, "BESCOM").path("id").asString();
        BigDecimal aBefore = balance(aFrom);
        BigDecimal bBefore = balance(bFrom);

        Res theirBill = pay(a, bBill, "2340.00", aFrom, stepUp(a, "PAYMENT"), idempotencyKey());
        assertThat(theirBill.status()).as("%s", theirBill).isEqualTo(404);
        assertThat(theirBill.code()).isEqualTo("NOT_FOUND");
        Res theirAccount = pay(a, aBill, "2340.00", bFrom, stepUp(a, "PAYMENT"), idempotencyKey());
        assertThat(theirAccount.status()).as("%s", theirAccount).isEqualTo(404);
        Res nobody = pay(a, "bil_doesnotexist0000000", "2340.00", aFrom, stepUp(a, "PAYMENT"), idempotencyKey());
        assertThat(nobody.status()).as("%s", nobody).isEqualTo(404);

        assertThat(balance(aFrom)).isEqualByComparingTo(aBefore);
        assertThat(balance(bFrom)).isEqualByComparingTo(bBefore);
        assertThat(billerRow(aBill).get("status")).isEqualTo("due");
        assertThat(billerRow(bBill).get("status")).isEqualTo("due");
        assertThat(entries(a, aBill)).isZero();
        assertThat(entries(b, bBill)).isZero();
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private Res pay(Session s, String billerId, String amount, String fromAccountId, String stepUpToken, String key) {
        Map<String, Object> body = new HashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("fromAccountId", fromAccountId);
        Api.Request r = api.post("/bills/" + billerId + "/pay").as(s).json(body);
        if (stepUpToken != null) {
            r.stepUp(stepUpToken);
        }
        if (key != null) {
            r.idempotencyKey(key);
        }
        return r.send();
    }

    private JsonNode biller(Session s, String provider) {
        for (JsonNode b : snapshot(s).path("billers").values()) {
            if (provider.equals(b.path("provider").asString())) {
                return b;
            }
        }
        throw new AssertionError("no " + provider + " biller for " + s);
    }

    private JsonNode accountOfType(Session s, String type) {
        for (JsonNode a : snapshot(s).path("accounts").values()) {
            if (type.equals(a.path("type").asString())) {
                return a;
            }
        }
        throw new AssertionError("no " + type + " account for " + s);
    }

    private Map<String, Object> billerRow(String billerId) {
        return jdbc.sql("SELECT status, amount_due FROM billers WHERE id = :id").param("id", billerId).query()
                .singleRow();
    }

    private int entries(Session s, String relatedId) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u AND related_id = :r")
                .param("u", s.userId()).param("r", relatedId).query(Integer.class).single();
    }

    private int notifications(Session s, String title) {
        return jdbc.sql("SELECT COUNT(*) FROM notifications WHERE user_id = :u AND title = :t")
                .param("u", s.userId()).param("t", title).query(Integer.class).single();
    }

    private int allNotifications(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM notifications WHERE user_id = :u").param("u", s.userId())
                .query(Integer.class).single();
    }

    private int audits(Session s, String action) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE subject_user_id = :u AND action = :a AND outcome = 'SUCCESS'")
                .param("u", s.userId()).param("a", action).query(Integer.class).single();
    }

    private int keyRows(Session s, String key) {
        return jdbc.sql("SELECT COUNT(*) FROM idempotency_keys WHERE user_id = :u AND idem_key = :k")
                .param("u", s.userId()).param("k", key).query(Integer.class).single();
    }

    private static boolean absent(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull();
    }
}
