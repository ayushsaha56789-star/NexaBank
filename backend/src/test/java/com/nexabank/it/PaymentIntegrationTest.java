package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;

import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

/**
 * Money transfers end to end: the MPIN step-up, idempotency, and what happens when requests race.
 * The race tests run real parallel requests against MySQL row locks.
 */
class PaymentIntegrationTest extends IntegrationTestBase {

    // ---- step-up ------------------------------------------------------------------------------------

    @Test
    void aTransferNeedsAStepUpTokenAndSpendsIt() {
        Session s = newCustomer();
        Transfer t = transferFrom(s, "1500.00");
        BigDecimal before = balance(t.accountId);

        Res none = t.send(null, idempotencyKey());
        assertThat(none.status()).as("%s", none).isEqualTo(403);
        assertThat(none.code()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(balance(t.accountId)).isEqualByComparingTo(before);

        String token = stepUp(s, "PAYMENT");
        Res ok = t.send(token, idempotencyKey());
        assertThat(ok.status()).as("%s", ok).isEqualTo(200);
        assertThat(ok.json().path("account").path("balance").decimalValue())
                .isEqualByComparingTo(before.subtract(new BigDecimal("1500.00")));
        assertThat(ok.json().path("transaction").path("type").asString()).isEqualTo("debit");

        Res reused = t.send(token, idempotencyKey());
        assertThat(reused.status()).as("the same token for a second payment: %s", reused).isEqualTo(403);
        assertThat(balance(t.accountId)).isEqualByComparingTo(before.subtract(new BigDecimal("1500.00")));
    }

    @Test
    void aStepUpTokenIsBoundToItsPurposeAndSession() {
        Session s = newCustomer();
        Session otherDevice = signInAgain(s);
        Transfer t = transferFrom(s, "100.00");
        String cardId = snapshot(s).path("cards").get(0).path("id").asString();

        String reveal = stepUp(s, "CARD_REVEAL");
        assertThat(t.send(reveal, idempotencyKey()).status()).as("CARD_REVEAL token on a payment").isEqualTo(403);

        String payment = stepUp(s, "PAYMENT");
        Res wrongPurpose = api.post("/cards/" + cardId + "/reveal").as(s).stepUp(payment).send();
        assertThat(wrongPurpose.status()).as("PAYMENT token on a card reveal: %s", wrongPurpose).isEqualTo(403);

        String mine = stepUp(s, "PAYMENT");
        Res elsewhere = api.post("/transfers").as(otherDevice).stepUp(mine).idempotencyKey(idempotencyKey())
                .json(t.body).send();
        assertThat(elsewhere.status()).as("a token from another session: %s", elsewhere).isEqualTo(403);

        String fresh = stepUp(s, "CARD_REVEAL");
        Res revealed = api.post("/cards/" + cardId + "/reveal").as(s).stepUp(fresh).send();
        assertThat(revealed.status()).as("%s", revealed).isEqualTo(200);
        assertThat(revealed.header("Cache-Control").orElse("")).contains("no-store");
    }

    @Test
    void aStepUpTokenExpiresAfterTwoMinutes() {
        Session s = newCustomer();
        Transfer t = transferFrom(s, "100.00");
        String token = stepUp(s, "PAYMENT");
        clock.advance(Duration.ofSeconds(125));
        assertThat(t.send(token, idempotencyKey()).status()).isEqualTo(403);
    }

    @Test
    void aTokenSpentOnAFailedPaymentStaysSpent() {
        Session s = newCustomer();
        Transfer t = transferFrom(s, "100.00");
        jdbc.sql("UPDATE accounts SET balance = 50.00 WHERE id = :id").param("id", t.accountId).update();
        String token = stepUp(s, "PAYMENT");
        Res poor = t.send(token, idempotencyKey());
        assertThat(poor.status()).as("%s", poor).isEqualTo(422);
        assertThat(poor.code()).isEqualTo("INSUFFICIENT_FUNDS");
        jdbc.sql("UPDATE accounts SET balance = 5000.00 WHERE id = :id").param("id", t.accountId).update();
        assertThat(t.send(token, idempotencyKey()).status()).as("the spent token").isEqualTo(403);
    }

    @Test
    void badAmountsMoveNoMoney() {
        Session s = newCustomer();
        Transfer t = transferFrom(s, "1.00");
        BigDecimal before = balance(t.accountId);
        for (Object amount : List.of(0, -100, "12.345", "abc", 500_001, "1e-3")) {
            Map<String, Object> body = new HashMap<>(t.body);
            body.put("amount", amount);
            Res r = api.post("/transfers").as(s).stepUp(stepUp(s, "PAYMENT")).idempotencyKey(idempotencyKey())
                    .json(body).send();
            assertThat(r.status()).as("amount %s: %s", amount, r).isBetween(400, 422);
        }
        assertThat(balance(t.accountId)).isEqualByComparingTo(before);
    }

    // ---- idempotency ----------------------------------------------------------------------------------

    @Test
    void aRetryWithTheSameKeyReplaysAndMovesNoMoreMoney() {
        Session s = newCustomer();
        Transfer t = transferFrom(s, "750.00");
        BigDecimal before = balance(t.accountId);
        String key = idempotencyKey();

        Res first = t.send(stepUp(s, "PAYMENT"), key);
        assertThat(first.status()).as("%s", first).isEqualTo(200);
        Res retry = t.send(null, key);
        assertThat(retry.status()).as("replay needs no new step-up: %s", retry).isEqualTo(200);
        assertThat(retry.header("Idempotent-Replayed")).contains("true");
        assertThat(retry.text()).isEqualTo(first.text());
        assertThat(balance(t.accountId)).isEqualByComparingTo(before.subtract(new BigDecimal("750.00")));

        Map<String, Object> other = new HashMap<>(t.body);
        other.put("amount", "751.00");
        Res changed = api.post("/transfers").as(s).stepUp(stepUp(s, "PAYMENT")).idempotencyKey(key).json(other).send();
        assertThat(changed.status()).as("%s", changed).isEqualTo(422);
        assertThat(changed.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");

        Res missing = t.send(stepUp(s, "PAYMENT"), null);
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(balance(t.accountId)).isEqualByComparingTo(before.subtract(new BigDecimal("750.00")));
    }

    @Test
    void keysArePerCustomer() {
        Session a = newCustomer();
        Session b = newCustomer();
        String key = idempotencyKey();
        Transfer ta = transferFrom(a, "10.00");
        Transfer tb = transferFrom(b, "10.00");
        assertThat(ta.send(stepUp(a, "PAYMENT"), key).status()).isEqualTo(200);
        Res r = tb.send(stepUp(b, "PAYMENT"), key);
        assertThat(r.status()).as("B's payment with A's key is B's own: %s", r).isEqualTo(200);
        assertThat(r.header("Idempotent-Replayed")).isEmpty();
        assertThat(r.json().path("account").path("id").asString()).isEqualTo(tb.accountId);
    }

    // ---- races ------------------------------------------------------------------------------------------

    @Test
    void parallelPaymentsNeverOverdraw() throws Exception {
        Session s = newCustomer();
        Transfer t = transferFrom(s, "2000.00");
        jdbc.sql("UPDATE accounts SET balance = 10000.00 WHERE id = :id").param("id", t.accountId).update();
        int debitsBefore = debits(t.accountId);
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tokens.add(stepUp(s, "PAYMENT"));
        }

        List<Res> results = race(8, i -> t.send(tokens.get(i), idempotencyKey()));

        long ok = results.stream().filter(r -> r.status() == 200).count();
        long poor = results.stream().filter(r -> "INSUFFICIENT_FUNDS".equals(r.code())).count();
        assertThat(ok).as("%s", results).isEqualTo(5);
        assertThat(poor).as("%s", results).isEqualTo(3);
        assertThat(balance(t.accountId)).isEqualByComparingTo("0.00");
        assertThat(debits(t.accountId) - debitsBefore).isEqualTo(5);
    }

    @Test
    void theSameKeySentTwiceAtOnceMovesMoneyOnce() throws Exception {
        Session s = newCustomer();
        Transfer t = transferFrom(s, "300.00");
        BigDecimal before = balance(t.accountId);
        String key = idempotencyKey();
        String t1 = stepUp(s, "PAYMENT");
        String t2 = stepUp(s, "PAYMENT");

        List<Res> results = race(2, i -> t.send(i == 0 ? t1 : t2, key));

        for (Res r : results) {
            assertThat(r.status()).as("%s", r).isIn(200, 409);
        }
        assertThat(results.stream().filter(r -> r.status() == 200 && r.header("Idempotent-Replayed").isEmpty()).count())
                .as("exactly one did the work: %s", results).isEqualTo(1);
        assertThat(balance(t.accountId)).isEqualByComparingTo(before.subtract(new BigDecimal("300.00")));
    }

    // ---- MPIN -------------------------------------------------------------------------------------------

    @Test
    void threeWrongMpinsLockItUntilResetWithThePassword() {
        Session s = newCustomer();
        Res first = verifyMpin(s, "8642");
        assertThat(first.status()).as("%s", first).isEqualTo(422);
        assertThat(first.json().path("attemptsLeft").asInt()).isEqualTo(2);
        assertThat(verifyMpin(s, "8642").json().path("attemptsLeft").asInt()).isEqualTo(1);
        Res third = verifyMpin(s, "8642");
        assertThat(third.status()).as("%s", third).isIn(422, 423);

        Res right = verifyMpin(s, MPIN);
        assertThat(right.status()).as("the right MPIN while locked: %s", right).isEqualTo(423);
        assertThat(right.code()).isEqualTo("MPIN_LOCKED");
        assertThat(right.field("stepUpToken")).isNull();

        Res wrongPassword = api.post("/me/mpin").as(s).json(Map.of("password", "Wrong#Pass2027", "newMpin", "3819"))
                .send();
        assertThat(wrongPassword.status()).as("%s", wrongPassword).isEqualTo(422);
        Res reset = api.post("/me/mpin").as(s).json(Map.of("password", PASSWORD, "newMpin", "3819")).send();
        assertThat(reset.status()).as("%s", reset).isEqualTo(204);
        assertThat(verifyMpin(s, "3819").status()).isEqualTo(200);
        assertThat(verifyMpin(s, MPIN).status()).as("the old MPIN").isEqualTo(422);
    }

    @Test
    void anMpinLockLiftsAfterAnHour() {
        Session s = newCustomer();
        for (int i = 0; i < 3; i++) {
            verifyMpin(s, "8642");
        }
        assertThat(verifyMpin(s, MPIN).status()).isEqualTo(423);
        clock.advance(Duration.ofMinutes(61));
        Session again = signIn(s.email(), s.password());
        assertThat(verifyMpin(again, MPIN).status()).isEqualTo(200);
    }

    @Test
    void parallelMpinGuessesCannotGetPastTheLimit() throws Exception {
        Session s = newCustomer();
        List<Res> results = race(12, i -> verifyMpin(s, String.format("%04d", 3000 + i * 7)));

        assertThat(results).allSatisfy(r -> assertThat(r.status()).as("%s", r).isIn(422, 423));
        long counted = results.stream().filter(r -> "MPIN_INVALID".equals(r.code())).count();
        assertThat(counted).as("wrong guesses the server counted: %s", results).isLessThanOrEqualTo(3);
        Integer failures = jdbc.sql("SELECT mpin_failed FROM users WHERE id = :id").param("id", s.userId())
                .query(Integer.class).single();
        assertThat(failures).isLessThanOrEqualTo(3);
        assertThat(verifyMpin(s, MPIN).status()).as("locked afterwards").isEqualTo(423);
    }

    @Test
    void noMpinMeansNoStepUp() {
        Session s = registerWithoutMpin();
        Res r = verifyMpin(s, MPIN);
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.code()).isEqualTo("MPIN_NOT_SET");
        Res badPurpose = api.post("/me/mpin/verify").as(s).json(Map.of("mpin", MPIN, "purpose", "EVERYTHING")).send();
        assertThat(badPurpose.status()).isBetween(400, 422);
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private Res verifyMpin(Session s, String mpin) {
        return api.post("/me/mpin/verify").as(s).json(Map.of("mpin", mpin, "purpose", "PAYMENT")).send();
    }

    private int debits(String accountId) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE account_id = :id AND direction = 'debit'")
                .param("id", accountId).query(Integer.class).single();
    }

    /** Runs {@code n} requests at the same moment and returns their responses in order. */
    private static List<Res> race(int n, IntFunction<Res> request) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            List<Future<Res>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    go.await();
                    return request.apply(index);
                }));
            }
            go.countDown();
            List<Res> out = new ArrayList<>();
            for (Future<Res> f : futures) {
                out.add(f.get());
            }
            return out;
        }
    }

    /** An IMPS transfer from the customer's primary savings account to their first saved payee. */
    private Transfer transferFrom(Session s, String amount) {
        String accountId = primaryAccount(s).path("id").asString();
        String payeeId = snapshot(s).path("payees").get(0).path("id").asString();
        Map<String, Object> body = new HashMap<>();
        body.put("fromAccountId", accountId);
        body.put("amount", new BigDecimal(amount));
        body.put("mode", "IMPS");
        body.put("note", "Integration test");
        body.put("payeeId", payeeId);
        return new Transfer(s, accountId, body);
    }

    private final class Transfer {
        final Session session;
        final String accountId;
        final Map<String, Object> body;

        Transfer(Session session, String accountId, Map<String, Object> body) {
            this.session = session;
            this.accountId = accountId;
            this.body = body;
        }

        Res send(String stepUpToken, String key) {
            Api.Request r = api.post("/transfers").as(session).json(body);
            if (stepUpToken != null) {
                r.stepUp(stepUpToken);
            }
            if (key != null) {
                r.idempotencyKey(key);
            }
            return r.send();
        }
    }
}
