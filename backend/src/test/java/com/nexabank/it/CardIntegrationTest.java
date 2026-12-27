package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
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

import com.nexabank.audit.AuditActions;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * Credit card bills and reward points end to end. The demo NexaOne Metal card owes 68,420.50 with
 * a minimum due of 3,421 and has 24,580 points; the Platinum Debit card has no bill.
 */
class CardIntegrationTest extends IntegrationTestBase {

    private static final String CREDIT = "NexaOne Metal";
    private static final String DEBIT = "Platinum Debit";

    // ---- paying the card ------------------------------------------------------------------------------

    @Test
    void payingTheCardLowersWhatIsOwedAndMakesItsBillerOnce() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        JsonNode card = card(s, CREDIT);
        String cardId = card.path("id").asString();
        assertThat(card.path("used").decimalValue()).isEqualByComparingTo("68420.50");
        BigDecimal before = balance(from);
        int billers = billers(s);
        int alerts = notifications(s, CREDIT + " bill paid");

        Res paid = pay(s, cardId, "5000.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(paid.status()).as("%s", paid).isEqualTo(200);
        JsonNode body = paid.json();
        assertThat(body.path("card").path("used").decimalValue()).isEqualByComparingTo("63420.50");
        assertThat(body.path("card").path("minDue").decimalValue()).isEqualByComparingTo("0");
        JsonNode biller = body.path("biller");
        assertThat(biller.path("category").asString()).isEqualTo("credit-card");
        assertThat(biller.path("provider").asString()).isEqualTo(CREDIT);
        assertThat(biller.path("consumerNumber").asString()).isEqualTo(card.path("last4").asString());
        assertThat(biller.path("amountDue").decimalValue()).isEqualByComparingTo("63420.50");
        assertThat(biller.path("dueDate").asString()).isEqualTo(body.path("card").path("dueDate").asString());
        assertThat(biller.path("status").asString()).isNotEqualTo("paid");
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("5000.00")));
        assertThat(billers(s)).as("the card's biller was made").isEqualTo(billers + 1);

        Map<String, Object> row = jdbc.sql("""
                SELECT kind, direction, amount FROM transactions WHERE user_id = :u AND related_id = :r
                """).param("u", s.userId()).param("r", cardId).query().singleRow();
        assertThat(row.get("kind")).isEqualTo("CARD_PAYMENT");
        assertThat(row.get("direction")).isEqualTo("debit");
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo("5000");
        Map<String, Object> stored = cardRow(cardId);
        assertThat((BigDecimal) stored.get("used")).isEqualByComparingTo("63420.50");
        assertThat((BigDecimal) stored.get("min_due")).isEqualByComparingTo("0");
        assertThat(notifications(s, CREDIT + " bill paid")).isEqualTo(alerts + 1);
        assertThat(audits(s, AuditActions.CARD_PAYMENT)).isEqualTo(1);

        // A second payment follows the same biller rather than making another.
        Res again = pay(s, cardId, "1000.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(again.status()).as("%s", again).isEqualTo(200);
        assertThat(again.json().path("biller").path("id").asString()).isEqualTo(biller.path("id").asString());
        assertThat(again.json().path("biller").path("amountDue").decimalValue()).isEqualByComparingTo("62420.50");
        assertThat(billers(s)).isEqualTo(billers + 1);
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("6000.00")));
    }

    @Test
    void payingTheCardsBillerPaysTheCard() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String cardId = card(s, CREDIT).path("id").asString();
        Res first = pay(s, cardId, "420.50", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(first.status()).as("%s", first).isEqualTo(200);
        String billerId = first.json().path("biller").path("id").asString();

        Res viaBill = payBill(s, billerId, "8000.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(viaBill.status()).as("%s", viaBill).isEqualTo(200);
        assertThat(viaBill.json().path("card").path("id").asString()).isEqualTo(cardId);
        assertThat(viaBill.json().path("card").path("used").decimalValue()).isEqualByComparingTo("60000.00");
        assertThat(viaBill.json().path("biller").path("amountDue").decimalValue()).isEqualByComparingTo("60000.00");
        assertThat((BigDecimal) cardRow(cardId).get("used")).isEqualByComparingTo("60000.00");

        // Through the biller too, the card is not paid more than it owes.
        jdbc.sql("UPDATE cards SET used = 1000.00 WHERE id = :id").param("id", cardId).update();
        BigDecimal before = balance(from);
        Res over = payBill(s, billerId, "1500.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(over.status()).as("%s", over).isEqualTo(422);
        assertThat(over.code()).isEqualTo("CARD_AMOUNT");
        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat((BigDecimal) cardRow(cardId).get("used")).isEqualByComparingTo("1000.00");
    }

    @Test
    void onlyWhatIsOwedOnAnOwnCreditCardCanBePaid() {
        Session s = newCustomer();
        Session other = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String cardId = card(s, CREDIT).path("id").asString();
        BigDecimal before = balance(from);

        Res over = pay(s, cardId, "68420.51", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(over.status()).as("%s", over).isEqualTo(422);
        assertThat(over.code()).isEqualTo("CARD_AMOUNT");

        Res debit = pay(s, card(s, DEBIT).path("id").asString(), "100.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(debit.status()).as("%s", debit).isEqualTo(422);
        assertThat(debit.code()).isEqualTo("CARD_AMOUNT");
        assertThat(debit.field("message")).isEqualTo("Only a credit card has a bill to pay.");

        String theirCard = card(other, CREDIT).path("id").asString();
        Res theirs = pay(s, theirCard, "100.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(theirs.status()).as("%s", theirs).isEqualTo(404);
        assertThat((BigDecimal) cardRow(theirCard).get("used")).isEqualByComparingTo("68420.50");

        Res none = pay(s, cardId, "100.00", from, null, idempotencyKey());
        assertThat(none.status()).as("%s", none).isEqualTo(403);
        assertThat(none.code()).isEqualTo("STEP_UP_REQUIRED");

        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat((BigDecimal) cardRow(cardId).get("used")).isEqualByComparingTo("68420.50");

        // Exactly what is owed is fine.
        Res all = pay(s, cardId, "68420.50", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(all.status()).as("%s", all).isEqualTo(200);
        assertThat(all.json().path("card").path("used").decimalValue()).isEqualByComparingTo("0");
        assertThat(all.json().path("biller").path("status").asString()).isEqualTo("paid");
    }

    @Test
    void aBlockedCardsBillCanStillBePaid() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String cardId = card(s, CREDIT).path("id").asString();
        Res blocked = api.post("/cards/" + cardId + "/block").as(s).stepUp(stepUp(s, "CARD_BLOCK"))
                .json(Map.of("reason", "Lost")).send();
        assertThat(blocked.status()).as("%s", blocked).isEqualTo(200);
        assertThat(blocked.field("status")).isEqualTo("blocked");

        Res paid = pay(s, cardId, "2500.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(paid.status()).as("%s", paid).isEqualTo(200);
        assertThat(paid.json().path("card").path("used").decimalValue()).isEqualByComparingTo("65920.50");
        assertThat(paid.json().path("card").path("status").asString()).isEqualTo("blocked");
    }

    @Test
    void parallelPaymentsNeverPayMoreThanIsOwed() throws Exception {
        Session s = newCustomer();
        Session second = signInAgain(s);
        String from = primaryAccount(s).path("id").asString();
        String cardId = card(s, CREDIT).path("id").asString();
        jdbc.sql("UPDATE cards SET used = 1000.00 WHERE id = :id").param("id", cardId).update();
        BigDecimal before = balance(from);
        List<Session> sessions = List.of(s, second);
        List<String> tokens = List.of(stepUp(s, "PAYMENT"), stepUp(second, "PAYMENT"));

        List<Res> results = race(2, i -> pay(sessions.get(i), cardId, "700.00", from, tokens.get(i), idempotencyKey()));

        assertThat(results.stream().filter(r -> r.status() == 200).count()).as("%s", results).isEqualTo(1);
        assertThat(results.stream().filter(r -> "CARD_AMOUNT".equals(r.code())).count()).as("%s", results)
                .isEqualTo(1);
        assertThat((BigDecimal) cardRow(cardId).get("used")).isEqualByComparingTo("300.00");
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("700.00")));
        assertThat(entries(s, cardId)).isEqualTo(1);
    }

    // ---- reward points ----------------------------------------------------------------------------------

    @Test
    void redeemingTurnsEveryPointIntoACreditOnce() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String cardId = card(s, CREDIT).path("id").asString();
        // Make the card's biller first, so the redemption has one to follow.
        Res paid = pay(s, cardId, "1000.00", from, stepUp(s, "PAYMENT"), idempotencyKey());
        assertThat(paid.status()).as("%s", paid).isEqualTo(200);
        int transactions = transactions(s);
        BigDecimal before = balance(from);
        int alerts = notifications(s, "Reward points redeemed");
        String key = idempotencyKey();

        Res redeemed = redeem(s, cardId, key);
        assertThat(redeemed.status()).as("%s", redeemed).isEqualTo(200);
        JsonNode body = redeemed.json();
        assertThat(body.path("points").asInt()).isEqualTo(24580);
        assertThat(body.path("value").decimalValue()).isEqualByComparingTo("6145.00");
        assertThat(body.path("card").path("rewardPoints").asInt()).isZero();
        assertThat(body.path("card").path("used").decimalValue()).isEqualByComparingTo("61275.50");
        assertThat(body.path("biller").path("amountDue").decimalValue()).isEqualByComparingTo("61275.50");
        Map<String, Object> stored = cardRow(cardId);
        assertThat((BigDecimal) stored.get("used")).isEqualByComparingTo("61275.50");
        assertThat(((Number) stored.get("reward_points")).intValue()).isZero();
        assertThat(transactions(s)).as("no money moves between accounts").isEqualTo(transactions);
        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat(notifications(s, "Reward points redeemed")).isEqualTo(alerts + 1);
        assertThat(audits(s, AuditActions.CARD_REDEEM)).isEqualTo(1);

        Res retry = redeem(s, cardId, key);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        assertThat(retry.header("Idempotent-Replayed")).contains("true");
        assertThat(retry.text()).isEqualTo(redeemed.text());

        Res empty = redeem(s, cardId, idempotencyKey());
        assertThat(empty.status()).as("%s", empty).isEqualTo(422);
        assertThat(empty.code()).isEqualTo("NOT_ENOUGH_POINTS");

        Res otherCard = redeem(s, card(s, DEBIT).path("id").asString(), key);
        assertThat(otherCard.status()).as("the key belongs to the first card: %s", otherCard).isEqualTo(422);
        assertThat(otherCard.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");

        Res noKey = api.post("/cards/" + cardId + "/redeem").as(s).send();
        assertThat(noKey.status()).as("%s", noKey).isEqualTo(400);
        assertThat(noKey.code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");

        assertThat((BigDecimal) cardRow(cardId).get("used")).as("credited once").isEqualByComparingTo("61275.50");
        assertThat(notifications(s, "Reward points redeemed")).isEqualTo(alerts + 1);
        assertThat(audits(s, AuditActions.CARD_REDEEM)).isEqualTo(1);
    }

    @Test
    void aDebitCardOrSomeoneElsesCardHasNoPointsToRedeem() {
        Session s = newCustomer();
        Session other = newCustomer();
        Res debit = redeem(s, card(s, DEBIT).path("id").asString(), idempotencyKey());
        assertThat(debit.status()).as("%s", debit).isEqualTo(422);
        assertThat(debit.code()).isEqualTo("NOT_ENOUGH_POINTS");
        assertThat(debit.field("message")).isEqualTo("Only a credit card earns reward points.");

        String theirCard = card(other, CREDIT).path("id").asString();
        Res theirs = redeem(s, theirCard, idempotencyKey());
        assertThat(theirs.status()).as("%s", theirs).isEqualTo(404);
        assertThat(((Number) cardRow(theirCard).get("reward_points")).intValue()).isEqualTo(24580);

        jdbc.sql("UPDATE cards SET reward_points = 499 WHERE id = :id").param("id", card(s, CREDIT).path("id").asString())
                .update();
        Res few = redeem(s, card(s, CREDIT).path("id").asString(), idempotencyKey());
        assertThat(few.status()).as("%s", few).isEqualTo(422);
        assertThat(few.code()).isEqualTo("NOT_ENOUGH_POINTS");
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private Res pay(Session s, String cardId, String amount, String fromAccountId, String stepUpToken, String key) {
        return send(s, "/cards/" + cardId + "/pay", amount, fromAccountId, stepUpToken, key);
    }

    private Res payBill(Session s, String billerId, String amount, String fromAccountId, String stepUpToken, String key) {
        return send(s, "/bills/" + billerId + "/pay", amount, fromAccountId, stepUpToken, key);
    }

    private Res send(Session s, String path, String amount, String fromAccountId, String stepUpToken, String key) {
        Map<String, Object> body = new HashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("fromAccountId", fromAccountId);
        Api.Request r = api.post(path).as(s).json(body);
        if (stepUpToken != null) {
            r.stepUp(stepUpToken);
        }
        if (key != null) {
            r.idempotencyKey(key);
        }
        return r.send();
    }

    private Res redeem(Session s, String cardId, String key) {
        return api.post("/cards/" + cardId + "/redeem").as(s).idempotencyKey(key).send();
    }

    private JsonNode card(Session s, String name) {
        for (JsonNode c : snapshot(s).path("cards").values()) {
            if (name.equals(c.path("name").asString())) {
                return c;
            }
        }
        throw new AssertionError("no " + name + " card for " + s);
    }

    private Map<String, Object> cardRow(String cardId) {
        return jdbc.sql("SELECT used, min_due, reward_points, status FROM cards WHERE id = :id").param("id", cardId)
                .query().singleRow();
    }

    private int billers(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM billers WHERE user_id = :u").param("u", s.userId())
                .query(Integer.class).single();
    }

    private int transactions(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u").param("u", s.userId())
                .query(Integer.class).single();
    }

    private int entries(Session s, String relatedId) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u AND related_id = :r")
                .param("u", s.userId()).param("r", relatedId).query(Integer.class).single();
    }

    private int notifications(Session s, String title) {
        return jdbc.sql("SELECT COUNT(*) FROM notifications WHERE user_id = :u AND title = :t")
                .param("u", s.userId()).param("t", title).query(Integer.class).single();
    }

    private int audits(Session s, String action) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE subject_user_id = :u AND action = :a AND outcome = 'SUCCESS'")
                .param("u", s.userId()).param("a", action).query(Integer.class).single();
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
}
