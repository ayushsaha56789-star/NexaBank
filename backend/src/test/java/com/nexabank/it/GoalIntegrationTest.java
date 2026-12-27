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
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;

import com.nexabank.audit.AuditActions;
import com.nexabank.common.Money;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * Savings goals end to end: moving money in up to the target, and closing a goal, which moves
 * what it holds back to an account. Goal money needs an Idempotency-Key but no MPIN.
 */
class GoalIntegrationTest extends IntegrationTestBase {

    @Test
    void fundingMovesMoneyIntoTheGoalUpToItsTarget() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String goalId = newGoal(s, "Goa trip", "10000");
        BigDecimal before = balance(from);
        String key = idempotencyKey();

        Res funded = fund(s, goalId, "2500.00", from, key);
        assertThat(funded.status()).as("%s", funded).isEqualTo(200);
        assertThat(funded.header("Idempotent-Replayed")).isEmpty();
        assertThat(funded.json().path("goal").path("saved").decimalValue()).isEqualByComparingTo("2500.00");
        assertThat(funded.json().path("account").path("balance").decimalValue())
                .isEqualByComparingTo(before.subtract(new BigDecimal("2500.00")));
        assertThat(funded.json().path("transaction").path("type").asString()).isEqualTo("debit");
        assertThat(saved(goalId)).isEqualByComparingTo("2500.00");
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("2500.00")));
        Map<String, Object> row = jdbc.sql("""
                SELECT kind, direction, amount, account_id FROM transactions WHERE user_id = :u AND related_id = :r
                """).param("u", s.userId()).param("r", goalId).query().singleRow();
        assertThat(row.get("kind")).isEqualTo("GOAL_FUNDING");
        assertThat(row.get("direction")).isEqualTo("debit");
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo("2500");
        assertThat(row.get("account_id")).isEqualTo(from);
        assertThat(audits(s, AuditActions.GOAL_FUNDING)).isEqualTo(1);

        Res retry = fund(s, goalId, "2500.00", from, key);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        assertThat(retry.header("Idempotent-Replayed")).contains("true");
        assertThat(retry.text()).isEqualTo(funded.text());
        assertThat(saved(goalId)).isEqualByComparingTo("2500.00");

        Res over = fund(s, goalId, "7500.01", from, idempotencyKey());
        assertThat(over.status()).as("%s", over).isEqualTo(422);
        assertThat(over.code()).isEqualTo("GOAL_AMOUNT");
        assertThat(over.field("message")).isEqualTo("Only ₹7,500 left to reach this goal.");
        assertThat(saved(goalId)).isEqualByComparingTo("2500.00");
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("2500.00")));

        Res rest = fund(s, goalId, "7500.00", from, idempotencyKey());
        assertThat(rest.status()).as("exactly what is left: %s", rest).isEqualTo(200);
        assertThat(saved(goalId)).isEqualByComparingTo("10000.00");
        assertThat(entries(s, goalId)).isEqualTo(2);
    }

    @Test
    void badFundRequestsAndBadAccountsMoveNothing() {
        Session s = newCustomer();
        Session other = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String goalId = newGoal(s, "New bike", "50000");
        BigDecimal before = balance(from);

        String key = idempotencyKey();
        for (String amount : new String[] { "0", "12.345", "200000.01" }) {
            Res bad = fund(s, goalId, amount, from, key);
            assertThat(bad.status()).as("amount %s: %s", amount, bad).isEqualTo(400);
            assertThat(bad.json().path("fields").has("amount")).as("%s", bad).isTrue();
        }
        assertThat(keyRows(s, key)).isZero();

        String fd = accountOfType(s, "fixed-deposit").path("id").asString();
        Res fromFd = fund(s, goalId, "1000.00", fd, idempotencyKey());
        assertThat(fromFd.status()).as("%s", fromFd).isEqualTo(422);
        assertThat(fromFd.code()).isEqualTo("ACCOUNT_NOT_ELIGIBLE");

        jdbc.sql("UPDATE accounts SET balance = 500.00 WHERE id = :id").param("id", from).update();
        Res poor = fund(s, goalId, "1000.00", from, idempotencyKey());
        assertThat(poor.status()).as("%s", poor).isEqualTo(422);
        assertThat(poor.code()).isEqualTo("INSUFFICIENT_FUNDS");
        jdbc.sql("UPDATE accounts SET balance = :b WHERE id = :id").param("b", before).param("id", from).update();

        String theirAccount = primaryAccount(other).path("id").asString();
        BigDecimal theirBefore = balance(theirAccount);
        Res theirs = fund(s, goalId, "1000.00", theirAccount, idempotencyKey());
        assertThat(theirs.status()).as("%s", theirs).isEqualTo(404);
        assertThat(balance(theirAccount)).isEqualByComparingTo(theirBefore);

        assertThat(saved(goalId)).isEqualByComparingTo("0");
        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat(entries(s, goalId)).isZero();
    }

    @Test
    void parallelFundsNeverPassTheTarget() throws Exception {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String goalId = newGoal(s, "Concert tickets", "5000");
        assertThat(fund(s, goalId, "4000.00", from, idempotencyKey()).status()).isEqualTo(200);
        BigDecimal before = balance(from);

        List<Res> results = race(2, i -> fund(s, goalId, "700.00", from, idempotencyKey()));

        assertThat(results.stream().filter(r -> r.status() == 200).count()).as("%s", results).isEqualTo(1);
        assertThat(results.stream().filter(r -> "GOAL_AMOUNT".equals(r.code())).count()).as("%s", results)
                .isEqualTo(1);
        assertThat(saved(goalId)).isEqualByComparingTo("4700.00");
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("700.00")));
    }

    @Test
    void aGoalWithMoneyNeedsAnAccountToCloseInto() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String goalId = newGoal(s, "Wedding gift", "20000");
        assertThat(fund(s, goalId, "3000.00", from, idempotencyKey()).status()).isEqualTo(200);
        String key = idempotencyKey();

        Res none = close(s, goalId, null, key);
        assertThat(none.status()).as("%s", none).isEqualTo(400);
        assertThat(none.json().path("fields").has("refundTo")).as("%s", none).isTrue();
        assertThat(none.field("message")).isEqualTo("Choose an account to move ₹3,000 back to.");
        assertThat(goalExists(goalId)).isTrue();
        assertThat(saved(goalId)).isEqualByComparingTo("3000.00");
        assertThat(keyRows(s, key)).as("the failure released the key").isZero();
    }

    @Test
    void closingAGoalMovesItsMoneyBackOnce() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String salary = accountOfType(s, "salary").path("id").asString();
        String goalId = newGoal(s, "Phone upgrade", "60000");
        assertThat(fund(s, goalId, "12000.00", from, idempotencyKey()).status()).isEqualTo(200);
        BigDecimal salaryBefore = balance(salary);
        String title = Money.format(new BigDecimal("12000.00")) + " added";
        int alerts = notifications(s, title);
        String key = idempotencyKey();

        Res closed = close(s, goalId, salary, key);
        assertThat(closed.status()).as("%s", closed).isEqualTo(200);
        JsonNode refund = closed.json().path("refund");
        assertThat(refund.path("account").path("id").asString()).isEqualTo(salary);
        assertThat(refund.path("account").path("balance").decimalValue())
                .isEqualByComparingTo(salaryBefore.add(new BigDecimal("12000.00")));
        assertThat(refund.path("transaction").path("type").asString()).isEqualTo("credit");
        assertThat(refund.path("transaction").path("amount").decimalValue()).isEqualByComparingTo("12000");
        assertThat(goalExists(goalId)).isFalse();
        assertThat(balance(salary)).isEqualByComparingTo(salaryBefore.add(new BigDecimal("12000.00")));
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM transactions
                WHERE user_id = :u AND related_id = :r AND kind = 'GOAL_REFUND' AND direction = 'credit'
                """).param("u", s.userId()).param("r", goalId).query(Integer.class).single()).isEqualTo(1);
        assertThat(notifications(s, title)).isEqualTo(alerts + 1);
        assertThat(audits(s, AuditActions.GOAL_DELETE)).isEqualTo(1);

        // A retry gets the stored answer, not "Goal not found", and refunds nothing more.
        Res retry = close(s, goalId, salary, key);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        assertThat(retry.header("Idempotent-Replayed")).contains("true");
        assertThat(retry.text()).isEqualTo(closed.text());
        Res again = close(s, goalId, salary, idempotencyKey());
        assertThat(again.status()).as("a new key: the goal is gone: %s", again).isEqualTo(404);
        assertThat(balance(salary)).isEqualByComparingTo(salaryBefore.add(new BigDecimal("12000.00")));
        assertThat(notifications(s, title)).isEqualTo(alerts + 1);
    }

    @Test
    void aRefundThatCannotLandLeavesTheGoalAsItWas() {
        Session s = newCustomer();
        Session other = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String goalId = newGoal(s, "Holiday", "30000");
        assertThat(fund(s, goalId, "5000.00", from, idempotencyKey()).status()).isEqualTo(200);

        String fd = accountOfType(s, "fixed-deposit").path("id").asString();
        BigDecimal fdBefore = balance(fd);
        Res toFd = close(s, goalId, fd, idempotencyKey());
        assertThat(toFd.status()).as("%s", toFd).isEqualTo(422);
        assertThat(toFd.code()).isEqualTo("ACCOUNT_NOT_ELIGIBLE");
        assertThat(balance(fd)).isEqualByComparingTo(fdBefore);

        String theirAccount = primaryAccount(other).path("id").asString();
        BigDecimal theirBefore = balance(theirAccount);
        Res toThem = close(s, goalId, theirAccount, idempotencyKey());
        assertThat(toThem.status()).as("%s", toThem).isEqualTo(404);
        assertThat(balance(theirAccount)).isEqualByComparingTo(theirBefore);

        assertThat(goalExists(goalId)).as("rolled back").isTrue();
        assertThat(saved(goalId)).isEqualByComparingTo("5000.00");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM transactions WHERE related_id = :r AND kind = 'GOAL_REFUND'")
                .param("r", goalId).query(Integer.class).single()).isZero();
    }

    @Test
    void anotherCustomersGoalIsNotFound() {
        Session s = newCustomer();
        Session other = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String theirGoal = newGoal(other, "Their goal", "40000");
        String theirFrom = primaryAccount(other).path("id").asString();
        assertThat(fund(other, theirGoal, "1000.00", theirFrom, idempotencyKey()).status()).isEqualTo(200);
        BigDecimal before = balance(from);

        Res fund = fund(s, theirGoal, "1000.00", from, idempotencyKey());
        assertThat(fund.status()).as("%s", fund).isEqualTo(404);
        Res close = close(s, theirGoal, from, idempotencyKey());
        assertThat(close.status()).as("%s", close).isEqualTo(404);

        assertThat(goalExists(theirGoal)).isTrue();
        assertThat(saved(theirGoal)).isEqualByComparingTo("1000.00");
        assertThat(balance(from)).isEqualByComparingTo(before);
    }

    @Test
    void anEmptyGoalIsJustDeleted() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        String goalId = newGoal(s, "Someday", "15000");
        BigDecimal before = balance(from);
        int transactions = transactions(s);

        Res closed = close(s, goalId, null, idempotencyKey());
        assertThat(closed.status()).as("%s", closed).isEqualTo(200);
        JsonNode refund = closed.json().path("refund");
        assertThat(refund.isMissingNode() || refund.isNull()).as("%s", closed).isTrue();
        assertThat(goalExists(goalId)).isFalse();
        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat(transactions(s)).isEqualTo(transactions);
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    /** A new goal with nothing saved, six months out. */
    private String newGoal(Session s, String name, String target) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("icon", "laptop");
        body.put("target", new BigDecimal(target));
        body.put("targetDate", LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).plusMonths(6).toString());
        body.put("theme", "ocean");
        Res r = api.post("/goals").as(s).json(body).send();
        assertThat(r.status()).as("new goal: %s", r).isEqualTo(201);
        return r.field("id");
    }

    private Res fund(Session s, String goalId, String amount, String fromAccountId, String key) {
        Map<String, Object> body = new HashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("fromAccountId", fromAccountId);
        return api.post("/goals/" + goalId + "/fund").as(s).idempotencyKey(key).json(body).send();
    }

    private Res close(Session s, String goalId, String refundTo, String key) {
        String path = "/goals/" + goalId + (refundTo == null ? "" : "?refundTo=" + refundTo);
        return api.delete(path).as(s).idempotencyKey(key).send();
    }

    private JsonNode accountOfType(Session s, String type) {
        for (JsonNode a : snapshot(s).path("accounts").values()) {
            if (type.equals(a.path("type").asString())) {
                return a;
            }
        }
        throw new AssertionError("no " + type + " account for " + s);
    }

    private BigDecimal saved(String goalId) {
        return jdbc.sql("SELECT saved FROM savings_goals WHERE id = :id").param("id", goalId).query(BigDecimal.class)
                .single();
    }

    private boolean goalExists(String goalId) {
        return jdbc.sql("SELECT COUNT(*) FROM savings_goals WHERE id = :id").param("id", goalId)
                .query(Integer.class).single() == 1;
    }

    private int entries(Session s, String relatedId) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u AND related_id = :r")
                .param("u", s.userId()).param("r", relatedId).query(Integer.class).single();
    }

    private int transactions(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u").param("u", s.userId())
                .query(Integer.class).single();
    }

    private int notifications(Session s, String title) {
        return jdbc.sql("SELECT COUNT(*) FROM notifications WHERE user_id = :u AND title = :t")
                .param("u", s.userId()).param("t", title).query(Integer.class).single();
    }

    private int audits(Session s, String action) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE subject_user_id = :u AND action = :a AND outcome = 'SUCCESS'")
                .param("u", s.userId()).param("a", action).query(Integer.class).single();
    }

    private int keyRows(Session s, String key) {
        return jdbc.sql("SELECT COUNT(*) FROM idempotency_keys WHERE user_id = :u AND idem_key = :k")
                .param("u", s.userId()).param("k", key).query(Integer.class).single();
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
