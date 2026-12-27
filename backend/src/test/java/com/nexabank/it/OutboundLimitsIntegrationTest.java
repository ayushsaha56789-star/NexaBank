package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;

import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

/**
 * The customer-wide limits on money leaving the bank, which bound what a taken-over session can
 * send whatever route it uses: new payees share one cap, an MPIN reset with the password starts a
 * cooling period, there is a ceiling per day, and payees can only be added a few at a time.
 */
class OutboundLimitsIntegrationTest extends IntegrationTestBase {

    @Test
    void newPayeesShareOneCapSoAddingMoreDoesNotMultiplyIt() {
        Session s = newCustomer();
        String account = primaryAccount(s).path("id").asString();
        fund(account, "500000.00");
        String first = addPayee(s);
        String second = addPayee(s);

        assertThat(pay(s, account, first, "30000", "IMPS").status()).isEqualTo(200);
        Res over = pay(s, account, second, "30000", "IMPS");
        assertThat(over.status()).as("%s", over).isEqualTo(422);
        assertThat(over.code()).isEqualTo("NEW_PAYEE_LIMIT");
        assertThat(over.field("message")).contains("in total").contains("₹20,000 left");
        assertThat(pay(s, account, second, "20000", "IMPS").status()).isEqualTo(200);
        assertThat(pay(s, account, addPayee(s), "1", "IMPS").code()).as("a third new payee").isEqualTo("NEW_PAYEE_LIMIT");

        String seeded = snapshot(s).path("payees").get(0).path("id").asString();
        assertThat(pay(s, account, seeded, "60000", "IMPS").status()).as("a long-standing payee").isEqualTo(200);

        clock.advance(Duration.ofHours(25));
        Session later = signInAgain(s);
        assertThat(pay(later, account, second, "60000", "IMPS").status()).as("no longer new").isEqualTo(200);
    }

    @Test
    void anMpinResetWithThePasswordHoldsPaymentsOutToASmallTotal() {
        Session s = newCustomer();
        String account = primaryAccount(s).path("id").asString();
        fund(account, "100000.00");
        String seeded = snapshot(s).path("payees").get(0).path("id").asString();
        assertThat(pay(s, account, seeded, "6000", "IMPS").status()).as("a first MPIN starts no cooling").isEqualTo(200);

        Res reset = api.post("/me/mpin").as(s).json(Map.of("password", PASSWORD, "newMpin", MPIN)).send();
        assertThat(reset.status()).as("%s", reset).isEqualTo(204);
        assertThat(pay(s, account, seeded, "4000", "IMPS").status()).isEqualTo(200);
        Res over = pay(s, account, seeded, "2000", "IMPS");
        assertThat(over.code()).as("%s", over).isEqualTo("MPIN_RESET_LIMIT");
        assertThat(over.field("message")).contains("₹1,000 left");
        Res upi = upi(s, account, "2000");
        assertThat(upi.code()).as("UPI too: %s", upi).isEqualTo("MPIN_RESET_LIMIT");

        Res changed = api.put("/me/mpin").as(s).json(Map.of("currentMpin", MPIN, "newMpin", "3819")).send();
        assertThat(changed.status()).isEqualTo(204);
        Res verify = api.post("/me/mpin/verify").as(s).json(Map.of("mpin", "3819", "purpose", "PAYMENT")).send();
        Res stillHeld = payWith(s, verify.field("stepUpToken"), account, seeded, "2000", "IMPS");
        assertThat(stillHeld.code()).as("changing it with the MPIN doesn't end the cooling").isEqualTo("MPIN_RESET_LIMIT");

        clock.advance(Duration.ofHours(25));
        Session later = signInAgain(s);
        Res verifyLater = api.post("/me/mpin/verify").as(later).json(Map.of("mpin", "3819", "purpose", "PAYMENT")).send();
        assertThat(payWith(later, verifyLater.field("stepUpToken"), account, seeded, "20000", "IMPS").status())
                .isEqualTo(200);
    }

    @Test
    void everythingThatLeavesTheBankInADayIsCapped() {
        Session s = newCustomer();
        String account = primaryAccount(s).path("id").asString();
        fund(account, "20000000.00");
        String seeded = snapshot(s).path("payees").get(0).path("id").asString();

        assertThat(pay(s, account, seeded, "9900000", "RTGS").status()).isEqualTo(200);
        Res upiOk = upi(s, account, "50000");
        assertThat(upiOk.status()).as("%s", upiOk).isEqualTo(200);
        Res over = pay(s, account, seeded, "200000", "RTGS");
        assertThat(over.code()).as("%s", over).isEqualTo("DAILY_LIMIT");
        assertThat(over.field("message")).contains("₹50,000 left today");
        assertThat(pay(s, account, seeded, "50000", "NEFT").status()).isEqualTo(200);
        assertThat(upi(s, account, "1").code()).isEqualTo("DAILY_LIMIT");
    }

    @Test
    void payeesCanOnlyBeAddedAFewAtATime() {
        Session s = newCustomer();
        for (int i = 0; i < 5; i++) {
            addPayee(s);
        }
        Res sixth = api.post("/payees").as(s).json(newPayee()).send();
        assertThat(sixth.status()).as("%s", sixth).isEqualTo(422);
        assertThat(sixth.code()).isEqualTo("PAYEE_LIMIT");

        clock.advance(Duration.ofHours(25));
        Session later = signInAgain(s);
        assertThat(api.post("/payees").as(later).json(newPayee()).send().status()).isEqualTo(201);
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private void fund(String accountId, String balance) {
        jdbc.sql("UPDATE accounts SET balance = :b WHERE id = :id").param("b", new BigDecimal(balance))
                .param("id", accountId).update();
    }

    private String addPayee(Session s) {
        Res r = api.post("/payees").as(s).json(newPayee()).send();
        assertThat(r.status()).as("add payee: %s", r).isEqualTo(201);
        return r.field("id");
    }

    private static Map<String, Object> newPayee() {
        String number = String.valueOf(ThreadLocalRandom.current().nextLong(100_000_000_000L, 999_999_999_999L));
        return Map.of("name", "Farah Khan", "bank", "Union Bank", "accountNumber", number, "ifsc", "UBIN0531234");
    }

    private Res pay(Session s, String account, String payeeId, String amount, String mode) {
        return payWith(s, stepUp(s, "PAYMENT"), account, payeeId, amount, mode);
    }

    private Res payWith(Session s, String stepUp, String account, String payeeId, String amount, String mode) {
        return api.post("/transfers").as(s).stepUp(stepUp).idempotencyKey(idempotencyKey())
                .json(Map.of("fromAccountId", account, "amount", new BigDecimal(amount), "mode", mode, "payeeId", payeeId))
                .send();
    }

    private Res upi(Session s, String account, String amount) {
        Map<String, Object> body = new HashMap<>();
        body.put("fromAccountId", account);
        body.put("amount", new BigDecimal(amount));
        body.put("mode", "UPI");
        body.put("upiId", "farah.k@okaxis");
        body.put("payeeName", "Farah Khan");
        return api.post("/transfers").as(s).stepUp(stepUp(s, "PAYMENT")).idempotencyKey(idempotencyKey()).json(body)
                .send();
    }
}
