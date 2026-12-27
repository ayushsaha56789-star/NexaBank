package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;

import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * The Idempotency-Key rules across every money route outside transfers: bill pay, card pay, reward
 * redemption, goal funding, goal close and opening a deposit.
 */
class MoneyIdempotencyIntegrationTest extends IntegrationTestBase {

    @Test
    void everyMoneyRouteNeedsAWellFormedKey() {
        Session s = newCustomer();
        Fixture f = fixture(s);
        State before = state(s, f);

        for (Route route : routes(s, f)) {
            Res missing = route.send(null);
            assertThat(missing.status()).as("%s without a key: %s", route.name, missing).isEqualTo(400);
            assertThat(missing.code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
            for (String bad : new String[] { "short", "has spaces in it", "x".repeat(65), "semi;colon-key" }) {
                Res invalid = route.send(bad);
                assertThat(invalid.status()).as("%s with key '%s': %s", route.name, bad, invalid).isEqualTo(400);
                assertThat(invalid.code()).isEqualTo("IDEMPOTENCY_KEY_INVALID");
            }
        }
        assertThat(state(s, f)).as("nothing moved").isEqualTo(before);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM idempotency_keys WHERE user_id = :u").param("u", s.userId())
                .query(Integer.class).single()).isZero();
    }

    @Test
    void aKeyBelongsToTheOperationItWasFirstUsedFor() {
        Session s = newCustomer();
        Fixture f = fixture(s);
        String otherGoal = newGoal(s, "Second goal");
        String key = idempotencyKey();

        Res funded = fund(s, f.goalId, "1000.00", f.from, key);
        assertThat(funded.status()).as("%s", funded).isEqualTo(200);
        State after = state(s, f);

        for (Route route : routes(s, f)) {
            if (route.name.equals("goal fund")) {
                continue;
            }
            Res reused = route.send(key);
            assertThat(reused.status()).as("%s with the goal-fund key: %s", route.name, reused).isEqualTo(422);
            assertThat(reused.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        }
        Res otherGoalFund = fund(s, otherGoal, "1000.00", f.from, key);
        assertThat(otherGoalFund.status()).as("another goal: %s", otherGoalFund).isEqualTo(422);
        assertThat(otherGoalFund.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        Res otherAccount = fund(s, f.goalId, "1000.00", f.salary, key);
        assertThat(otherAccount.status()).as("another account: %s", otherAccount).isEqualTo(422);

        assertThat(state(s, f)).as("nothing moved after the first").isEqualTo(after);
        Res replay = fund(s, f.goalId, "1000", f.from, key);
        assertThat(replay.status()).as("%s", replay).isEqualTo(200);
        assertThat(replay.header("Idempotent-Replayed")).contains("true");
        assertThat(replay.text()).isEqualTo(funded.text());
    }

    @Test
    void keysArePerCustomer() {
        Session a = newCustomer();
        Session b = newCustomer();
        Fixture fa = fixture(a);
        Fixture fb = fixture(b);
        String key = idempotencyKey();

        Res first = fund(a, fa.goalId, "1500.00", fa.from, key);
        assertThat(first.status()).as("%s", first).isEqualTo(200);
        BigDecimal bBefore = balance(fb.from);
        Res second = fund(b, fb.goalId, "1500.00", fb.from, key);
        assertThat(second.status()).as("B's request with A's key is B's own: %s", second).isEqualTo(200);
        assertThat(second.header("Idempotent-Replayed")).isEmpty();
        assertThat(second.json().path("goal").path("id").asString()).isEqualTo(fb.goalId);
        assertThat(balance(fb.from)).isEqualByComparingTo(bBefore.subtract(new BigDecimal("1500.00")));
    }

    @Test
    void theSameKeySentFourTimesAtOnceMovesMoneyOnce() throws Exception {
        Session s = newCustomer();
        Fixture f = fixture(s);
        BigDecimal before = balance(f.from);
        String key = idempotencyKey();

        List<Res> results = race(4, i -> fund(s, f.goalId, "2000.00", f.from, key));

        for (Res r : results) {
            assertThat(r.status()).as("%s", results).isIn(200, 409);
            if (r.status() == 409) {
                assertThat(r.code()).isEqualTo("REQUEST_IN_PROGRESS");
            }
        }
        List<Res> worked = results.stream().filter(r -> r.status() == 200 && r.header("Idempotent-Replayed").isEmpty())
                .toList();
        assertThat(worked).as("exactly one did the work: %s", results).hasSize(1);
        for (Res r : results) {
            if (r.status() == 200) {
                assertThat(r.text()).as("a replay is the same answer").isEqualTo(worked.getFirst().text());
            }
        }
        assertThat(balance(f.from)).isEqualByComparingTo(before.subtract(new BigDecimal("2000.00")));
        assertThat(jdbc.sql("SELECT saved FROM savings_goals WHERE id = :id").param("id", f.goalId)
                .query(BigDecimal.class).single()).isEqualByComparingTo("2000.00");
        assertThat(jdbc.sql("SELECT status FROM idempotency_keys WHERE user_id = :u AND idem_key = :k")
                .param("u", s.userId()).param("k", key).query(String.class).single()).isEqualTo("COMPLETED");
    }

    @Test
    void theSameBillPaymentSentTwiceAtOnceIsChargedOnce() throws Exception {
        Session s = newCustomer();
        Fixture f = fixture(s);
        BigDecimal before = balance(f.from);
        int entriesBefore = billEntries(s, f.bescomId);
        String key = idempotencyKey();
        String token = stepUp(s, "PAYMENT");

        List<Res> results = race(2, i -> payBill(s, f.bescomId, "2340.00", f.from, token, key));

        assertThat(results).allSatisfy(r -> assertThat(r.status()).as("%s", r).isIn(200, 409));
        assertThat(results.stream().filter(r -> r.status() == 200 && r.header("Idempotent-Replayed").isEmpty()).count())
                .as("exactly one did the work: %s", results).isEqualTo(1);
        assertThat(balance(f.from)).isEqualByComparingTo(before.subtract(new BigDecimal("2340.00")));
        assertThat(billEntries(s, f.bescomId)).isEqualTo(entriesBefore + 1);
    }

    @Test
    void everySuccessfulMoneyRouteReplaysItsAnswerByteForByte() {
        Session s = newCustomer();
        Fixture f = fixture(s);
        assertThat(fund(s, f.closeGoalId, "500.00", f.from, idempotencyKey()).status()).isEqualTo(200);

        for (Route route : routes(s, f)) {
            String key = idempotencyKey();
            Res first = route.send(key);
            assertThat(first.status()).as("%s: %s", route.name, first).isIn(200, 201);
            assertThat(first.header("Idempotent-Replayed")).isEmpty();
            State after = state(s, f);

            Res retry = route.sendRetry(key);
            assertThat(retry.status()).as("%s retry: %s", route.name, retry).isEqualTo(first.status());
            assertThat(retry.header("Idempotent-Replayed")).as(route.name).contains("true");
            assertThat(retry.text()).as(route.name).isEqualTo(first.text());
            assertThat(state(s, f)).as("%s moved nothing on the retry", route.name).isEqualTo(after);
        }
    }

    // ---- fixture ----------------------------------------------------------------------------------------

    /** One customer's ids for every route. */
    private record Fixture(String from, String salary, String bescomId, String creditCardId, String goalId,
            String closeGoalId) {
    }

    /** The money a route could move or change, to show that nothing did. */
    private record State(List<BigDecimal> balances, int transactions, int accounts, List<BigDecimal> goalsSaved,
            int goals, BigDecimal cardUsed, Integer points, String bescomStatus) {
    }

    private Fixture fixture(Session s) {
        JsonNode snap = snapshot(s);
        return new Fixture(primaryAccount(s).path("id").asString(), find(snap, "accounts", "type", "salary"),
                find(snap, "billers", "provider", "BESCOM"), find(snap, "cards", "name", "NexaOne Metal"),
                newGoal(s, "Fund me"), newGoal(s, "Close me"));
    }

    private State state(Session s, Fixture f) {
        String u = s.userId();
        return new State(
                jdbc.sql("SELECT balance FROM accounts WHERE user_id = :u ORDER BY id").param("u", u)
                        .query(BigDecimal.class).list().stream().map(BigDecimal::stripTrailingZeros).toList(),
                count("SELECT COUNT(*) FROM transactions WHERE user_id = :u", u),
                count("SELECT COUNT(*) FROM accounts WHERE user_id = :u", u),
                jdbc.sql("SELECT saved FROM savings_goals WHERE user_id = :u ORDER BY id").param("u", u)
                        .query(BigDecimal.class).list().stream().map(BigDecimal::stripTrailingZeros).toList(),
                count("SELECT COUNT(*) FROM savings_goals WHERE user_id = :u", u),
                jdbc.sql("SELECT used FROM cards WHERE id = :id").param("id", f.creditCardId).query(BigDecimal.class)
                        .single().stripTrailingZeros(),
                jdbc.sql("SELECT reward_points FROM cards WHERE id = :id").param("id", f.creditCardId)
                        .query(Integer.class).single(),
                jdbc.sql("SELECT status FROM billers WHERE id = :id").param("id", f.bescomId).query(String.class)
                        .single());
    }

    /**
     * A money route. {@code send} makes the request with a fresh step-up token where one is
     * needed; {@code sendRetry} repeats it as a client retry would, with no new token.
     */
    private record Route(String name, Function<String, Res> withToken, Function<String, Res> withoutToken) {
        Res send(String key) {
            return withToken.apply(key);
        }

        Res sendRetry(String key) {
            return withoutToken.apply(key);
        }
    }

    private List<Route> routes(Session s, Fixture f) {
        Map<String, Object> deposit = new HashMap<>();
        deposit.put("amount", new BigDecimal("10000.00"));
        deposit.put("months", 12);
        deposit.put("fromAccountId", f.from);
        return List.of(
                new Route("bill pay", k -> payBill(s, f.bescomId, "2340.00", f.from, stepUp(s, "PAYMENT"), k),
                        k -> payBill(s, f.bescomId, "2340.00", f.from, null, k)),
                new Route("card pay", k -> payCard(s, f.creditCardId, "1000.00", f.from, stepUp(s, "PAYMENT"), k),
                        k -> payCard(s, f.creditCardId, "1000.00", f.from, null, k)),
                new Route("card redeem", k -> redeem(s, f.creditCardId, k), k -> redeem(s, f.creditCardId, k)),
                new Route("goal fund", k -> fund(s, f.goalId, "1000.00", f.from, k),
                        k -> fund(s, f.goalId, "1000.00", f.from, k)),
                new Route("goal close", k -> close(s, f.closeGoalId, f.salary, k),
                        k -> close(s, f.closeGoalId, f.salary, k)),
                new Route("deposit open", k -> withKey(api.post("/deposits").as(s).json(deposit), k).send(),
                        k -> withKey(api.post("/deposits").as(s).json(deposit), k).send()));
    }

    // ---- requests ---------------------------------------------------------------------------------------

    private Res payBill(Session s, String billerId, String amount, String from, String token, String key) {
        return pay(s, "/bills/" + billerId + "/pay", amount, from, token, key);
    }

    private Res payCard(Session s, String cardId, String amount, String from, String token, String key) {
        return pay(s, "/cards/" + cardId + "/pay", amount, from, token, key);
    }

    private Res pay(Session s, String path, String amount, String from, String token, String key) {
        Api.Request r = api.post(path).as(s).json(money(amount, from));
        if (token != null) {
            r.stepUp(token);
        }
        return withKey(r, key).send();
    }

    private Res redeem(Session s, String cardId, String key) {
        return withKey(api.post("/cards/" + cardId + "/redeem").as(s), key).send();
    }

    private Res fund(Session s, String goalId, String amount, String from, String key) {
        return withKey(api.post("/goals/" + goalId + "/fund").as(s).json(money(amount, from)), key).send();
    }

    private Res close(Session s, String goalId, String refundTo, String key) {
        return withKey(api.delete("/goals/" + goalId + "?refundTo=" + refundTo).as(s), key).send();
    }

    private static Api.Request withKey(Api.Request r, String key) {
        return key == null ? r : r.idempotencyKey(key);
    }

    private static Map<String, Object> money(String amount, String from) {
        Map<String, Object> body = new HashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("fromAccountId", from);
        return body;
    }

    private String newGoal(Session s, String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("icon", "plane");
        body.put("target", new BigDecimal("100000"));
        body.put("targetDate", LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).plusMonths(6).toString());
        body.put("theme", "violet");
        Res r = api.post("/goals").as(s).json(body).send();
        assertThat(r.status()).as("new goal: %s", r).isEqualTo(201);
        return r.field("id");
    }

    private static String find(JsonNode snapshot, String list, String field, String value) {
        for (JsonNode n : snapshot.path(list).values()) {
            if (value.equals(n.path(field).asString())) {
                return n.path("id").asString();
            }
        }
        throw new AssertionError("no " + list + " with " + field + " = " + value);
    }

    private int billEntries(Session s, String billerId) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u AND related_id = :r")
                .param("u", s.userId()).param("r", billerId).query(Integer.class).single();
    }

    private int count(String sql, String userId) {
        return jdbc.sql(sql).param("u", userId).query(Integer.class).single();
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
