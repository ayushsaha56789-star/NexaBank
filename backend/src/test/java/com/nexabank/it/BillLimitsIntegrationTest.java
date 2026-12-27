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
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;

import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * Bill payments under the customer-wide limits on money leaving the bank. A biller added today is
 * as new as a payee added today and shares the same cap, a payment after an MPIN reset draws on
 * the same small total as a transfer, bills count toward the daily ceiling, and billers can only
 * be added a few at a time. Paying one's own NexaBank credit card is not money leaving the bank, so
 * none of this holds it. A fixed bill with nothing due can be paid early only up to its largest bill.
 */
class BillLimitsIntegrationTest extends IntegrationTestBase {

    private static final String OWN_CARD = "NexaOne Metal";

    @Test
    void billersAddedTodayShareTheNewPayeeCapWithNewPayees() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String first = addBiller(s, "mobile", "Airtel Postpaid", mobileNumber());
        String second = addBiller(s, "fastag", "NexaBank FASTag", vehicleNumber());
        BigDecimal before = balance(from);

        Res paid = pay(s, first, "40000", from);
        assertThat(paid.status()).as("%s", paid).isEqualTo(200);
        Res over = pay(s, second, "15000", from);
        assertThat(over.status()).as("adding a second biller doesn't double the cap: %s", over).isEqualTo(422);
        assertThat(over.code()).isEqualTo("NEW_PAYEE_LIMIT");
        assertThat(over.field("message")).contains("in total").contains("₹10,000 left");
        assertThat(entries(s, second)).isZero();

        // A transfer to a payee added today draws on the same ₹50,000.
        String payee = addPayee(s);
        Res transfer = transfer(s, from, payee, "10000.01", "IMPS");
        assertThat(transfer.code()).as("%s", transfer).isEqualTo("NEW_PAYEE_LIMIT");

        assertThat(pay(s, second, "10000", from).status()).as("exactly the cap").isEqualTo(200);
        assertThat(pay(s, first, "1", from).code()).isEqualTo("NEW_PAYEE_LIMIT");
        assertThat(transfer(s, from, payee, "1", "IMPS").code()).isEqualTo("NEW_PAYEE_LIMIT");
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("50000")));

        // The demo billers were saved months ago: they are not new, and the full cap doesn't hold them.
        assertThat(billersSavedLongBefore(s)).as("seeded billers are months old").isEqualTo(6);
        Res lic = pay(s, billerId(s, "LIC of India"), "18450", from);
        assertThat(lic.status()).as("a long-standing biller: %s", lic).isEqualTo(200);

        clock.advance(Duration.ofHours(25));
        Session later = signInAgain(s);
        Res nextDay = pay(later, second, "15000", from);
        assertThat(nextDay.status()).as("no longer new: %s", nextDay).isEqualTo(200);
    }

    @Test
    void payingOnesOwnCreditCardIsNotMoneyLeavingTheBank() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String cardId = cardId(s, OWN_CARD);

        // The first card payment saves the card's biller, so it is a biller added today.
        Res first = payCard(s, cardId, "1000", from);
        assertThat(first.status()).as("%s", first).isEqualTo(200);
        String cardBiller = billerId(s, OWN_CARD);
        Res big = pay(s, cardBiller, "60000", from);
        assertThat(big.status()).as("own card, over the new-payee cap: %s", big).isEqualTo(200);
        assertThat(big.json().path("card").path("used").decimalValue()).isEqualByComparingTo("7420.50");

        // Another bank's card with the same four digits is someone else's, and new.
        String lookalike = addBiller(s, "credit-card", "Other bank card", "4417");
        Res other = pay(s, lookalike, "60000", from);
        assertThat(other.code()).as("%s", other).isEqualTo("NEW_PAYEE_LIMIT");
        assertThat(other.field("message")).as("the ₹61,000 to the own card was not counted").contains("₹50,000 left");
        assertThat(pay(s, lookalike, "50000", from).status()).isEqualTo(200);

        // Nor does an MPIN reset hold payments to the own card.
        resetMpin(s);
        Res afterReset = pay(s, cardBiller, "6000", from);
        assertThat(afterReset.status()).as("%s", afterReset).isEqualTo(200);
        Res cardAfterReset = payCard(s, cardId, "1000", from);
        assertThat(cardAfterReset.status()).as("%s", cardAfterReset).isEqualTo(200);
        assertThat(cardAfterReset.json().path("card").path("used").decimalValue()).isEqualByComparingTo("420.50");
    }

    @Test
    void afterAnMpinResetBillsAndTransfersShareOneSmallTotal() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        assertThat(pay(s, billerId(s, "LIC of India"), "18450", from).status())
                .as("setting the first MPIN starts no cooling").isEqualTo(200);

        resetMpin(s);
        assertThat(pay(s, billerId(s, "BESCOM"), "2340", from).status()).isEqualTo(200);
        String jio = billerId(s, "Jio Postpaid");
        BigDecimal before = balance(from);
        Res over = pay(s, jio, "3000", from);
        assertThat(over.status()).as("%s", over).isEqualTo(422);
        assertThat(over.code()).isEqualTo("MPIN_RESET_LIMIT");
        assertThat(over.field("message")).contains("₹2,660 left");
        assertThat(entries(s, jio)).isZero();
        assertThat(balance(from)).isEqualByComparingTo(before);

        String seededPayee = snapshot(s).path("payees").get(0).path("id").asString();
        Res transfer = transfer(s, from, seededPayee, "2661", "IMPS");
        assertThat(transfer.code()).as("the bill payment counted: %s", transfer).isEqualTo("MPIN_RESET_LIMIT");

        Res ownCard = payCard(s, cardId(s, OWN_CARD), "6000", from);
        assertThat(ownCard.status()).as("own card: %s", ownCard).isEqualTo(200);
        assertThat(pay(s, jio, "2660", from).status()).as("exactly the cap").isEqualTo(200);
        String tataPlay = billerId(s, "Tata Play");
        assertThat(pay(s, tataPlay, "420", from).code()).isEqualTo("MPIN_RESET_LIMIT");

        clock.advance(Duration.ofHours(25));
        Session later = signInAgain(s);
        Res nextDay = pay(later, tataPlay, "420", from);
        assertThat(nextDay.status()).as("the cooling is over: %s", nextDay).isEqualTo(200);
    }

    @Test
    void billsCountTowardTheDailyCeilingWithTransfers() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        jdbc.sql("UPDATE accounts SET balance = 20000000.00 WHERE id = :id").param("id", from).update();
        String seededPayee = snapshot(s).path("payees").get(0).path("id").asString();
        assertThat(transfer(s, from, seededPayee, "9900000", "RTGS").status()).isEqualTo(200);

        String jio = billerId(s, "Jio Postpaid");
        Res over = pay(s, jio, "100000.01", from);
        assertThat(over.code()).as("%s", over).isEqualTo("DAILY_LIMIT");
        assertThat(over.field("message")).contains("₹1,00,000 left");
        assertThat(pay(s, jio, "100000", from).status()).isEqualTo(200);
        assertThat(pay(s, billerId(s, "Tata Play"), "420", from).code()).isEqualTo("DAILY_LIMIT");
        assertThat(transfer(s, from, seededPayee, "1", "IMPS").code()).isEqualTo("DAILY_LIMIT");
        Res ownCard = payCard(s, cardId(s, OWN_CARD), "5000", from);
        assertThat(ownCard.status()).as("own card: %s", ownCard).isEqualTo(200);
    }

    @Test
    void aBillWithNothingDueCanBePaidEarlyOnlyUpToItsLargestBill() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        JsonNode gas = biller(s, "Indraprastha Gas");
        assertThat(gas.path("amountDue").decimalValue()).isEqualByComparingTo("0");
        String gasId = gas.path("id").asString();
        BigDecimal before = balance(from);

        for (String amount : new String[] { "1400.01", "150000" }) {
            Res tooMuch = pay(s, gasId, amount, from);
            assertThat(tooMuch.status()).as("%s: %s", amount, tooMuch).isEqualTo(422);
            assertThat(tooMuch.code()).isEqualTo("BILL_AMOUNT");
            assertThat(tooMuch.field("message"))
                    .isEqualTo("Nothing is due on this bill. You can pay up to ₹1,400 in advance.");
        }
        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat(entries(s, gasId)).isZero();
        assertThat(pay(s, gasId, "1400", from).status()).isEqualTo(200);
        assertThat(pay(s, gasId, "250", from).status()).as("less is fine").isEqualTo(200);

        // A bill just paid is a bill with nothing due.
        String bescom = billerId(s, "BESCOM");
        assertThat(pay(s, bescom, "2340", from).status()).isEqualTo(200);
        Res early = pay(s, bescom, "4200.01", from);
        assertThat(early.code()).as("%s", early).isEqualTo("BILL_AMOUNT");
        assertThat(early.field("message")).isEqualTo("Nothing is due on this bill. You can pay up to ₹4,200 in advance.");
        assertThat(pay(s, bescom, "4200", from).status()).isEqualTo(200);

        // Mobile bills take what the customer chooses, paid or not.
        String jio = billerId(s, "Jio Postpaid");
        assertThat(pay(s, jio, "699", from).status()).isEqualTo(200);
        assertThat(pay(s, jio, "5000", from).status()).isEqualTo(200);
    }

    @Test
    void billersCanOnlyBeAddedAFewAtATime() {
        Session s = newCustomer();
        int seeded = billers(s);
        for (int i = 0; i < 5; i++) {
            addBiller(s, "mobile", "Airtel Postpaid", mobileNumber());
        }
        Res sixth = addBillerRes(s, "fastag", "NexaBank FASTag", vehicleNumber());
        assertThat(sixth.status()).as("%s", sixth).isEqualTo(422);
        assertThat(sixth.code()).isEqualTo("BILLER_LIMIT");
        assertThat(sixth.field("message")).isEqualTo("You can add up to 5 billers in 24 hours. Try again later.");
        assertThat(billers(s)).isEqualTo(seeded + 5);

        // The customer's own card is not someone new to pay.
        Res own = addBillerRes(s, "credit-card", OWN_CARD, "4417");
        assertThat(own.status()).as("%s", own).isEqualTo(201);
        assertThat(own.json().path("amountDue").decimalValue()).as("shows the card's bill").isEqualByComparingTo("68420.50");

        clock.advance(Duration.ofHours(25));
        Session later = signInAgain(s);
        Res nextDay = addBillerRes(later, "fastag", "NexaBank FASTag", vehicleNumber());
        assertThat(nextDay.status()).as("%s", nextDay).isEqualTo(201);
    }

    @Test
    void billersAddedAllAtOnceStillStopAtTheLimit() throws Exception {
        Session s = newCustomer();
        int seeded = billers(s);
        long base = ThreadLocalRandom.current().nextLong(900_000_000L, 999_999_000L);
        List<Res> out = race(8, i -> addBillerRes(s, "mobile", "Vi Postpaid", "9" + (base + i)));

        assertThat(out.stream().filter(r -> r.status() == 201).count()).as("%s", out).isEqualTo(5);
        assertThat(out.stream().filter(r -> r.status() == 422 && "BILLER_LIMIT".equals(r.code())).count())
                .as("%s", out).isEqualTo(3);
        assertThat(billers(s)).isEqualTo(seeded + 5);
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private Res pay(Session s, String billerId, String amount, String fromAccountId) {
        return money(s, "/bills/" + billerId + "/pay", amount, fromAccountId);
    }

    private Res payCard(Session s, String cardId, String amount, String fromAccountId) {
        return money(s, "/cards/" + cardId + "/pay", amount, fromAccountId);
    }

    private Res money(Session s, String path, String amount, String fromAccountId) {
        Map<String, Object> body = new HashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("fromAccountId", fromAccountId);
        return api.post(path).as(s).stepUp(stepUp(s, "PAYMENT")).idempotencyKey(idempotencyKey()).json(body).send();
    }

    private Res transfer(Session s, String fromAccountId, String payeeId, String amount, String mode) {
        return api.post("/transfers").as(s).stepUp(stepUp(s, "PAYMENT")).idempotencyKey(idempotencyKey())
                .json(Map.of("fromAccountId", fromAccountId, "amount", new BigDecimal(amount), "mode", mode,
                        "payeeId", payeeId))
                .send();
    }

    private void resetMpin(Session s) {
        Res reset = api.post("/me/mpin").as(s).json(Map.of("password", PASSWORD, "newMpin", MPIN)).send();
        assertThat(reset.status()).as("reset MPIN: %s", reset).isEqualTo(204);
    }

    private String addBiller(Session s, String category, String provider, String consumerNumber) {
        Res r = addBillerRes(s, category, provider, consumerNumber);
        assertThat(r.status()).as("add biller: %s", r).isEqualTo(201);
        return r.field("id");
    }

    private Res addBillerRes(Session s, String category, String provider, String consumerNumber) {
        return api.post("/billers").as(s)
                .json(Map.of("category", category, "provider", provider, "consumerNumber", consumerNumber)).send();
    }

    private String addPayee(Session s) {
        String number = String.valueOf(ThreadLocalRandom.current().nextLong(100_000_000_000L, 999_999_999_999L));
        Res r = api.post("/payees").as(s)
                .json(Map.of("name", "Farah Khan", "bank", "Union Bank", "accountNumber", number, "ifsc", "UBIN0531234"))
                .send();
        assertThat(r.status()).as("add payee: %s", r).isEqualTo(201);
        return r.field("id");
    }

    private static String mobileNumber() {
        return "9" + ThreadLocalRandom.current().nextLong(100_000_000L, 1_000_000_000L);
    }

    private static String vehicleNumber() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return "KA " + (10 + r.nextInt(90)) + " AB " + (1000 + r.nextInt(9000));
    }

    private JsonNode biller(Session s, String provider) {
        for (JsonNode b : snapshot(s).path("billers").values()) {
            if (provider.equals(b.path("provider").asString())) {
                return b;
            }
        }
        throw new AssertionError("no " + provider + " biller for " + s);
    }

    private String billerId(Session s, String provider) {
        return biller(s, provider).path("id").asString();
    }

    private String cardId(Session s, String name) {
        for (JsonNode c : snapshot(s).path("cards").values()) {
            if (name.equals(c.path("name").asString())) {
                return c.path("id").asString();
            }
        }
        throw new AssertionError("no " + name + " card for " + s);
    }

    private int billers(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM billers WHERE user_id = :u").param("u", s.userId())
                .query(Integer.class).single();
    }

    /** Billers saved at least 170 days before the customer's newest one. */
    private int billersSavedLongBefore(Session s) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM billers WHERE user_id = :u
                  AND created_at < (SELECT MAX(created_at) FROM billers WHERE user_id = :u) - INTERVAL 170 DAY
                """).param("u", s.userId()).query(Integer.class).single();
    }

    private int entries(Session s, String relatedId) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u AND related_id = :r")
                .param("u", s.userId()).param("r", relatedId).query(Integer.class).single();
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
