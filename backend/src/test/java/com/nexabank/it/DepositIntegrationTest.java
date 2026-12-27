package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nexabank.audit.AuditActions;
import com.nexabank.deposits.FdRates;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * Opening a fixed deposit end to end: the rate (with the senior bonus from the stored date of
 * birth), the new account, the two linked ledger rows, and idempotent retries. A deposit needs an
 * Idempotency-Key but no MPIN.
 */
class DepositIntegrationTest extends IntegrationTestBase {

    @Test
    void aDepositIsOpenedFromTheChosenAccountOnce() {
        Session s = newCustomer();
        JsonNode source = primaryAccount(s);
        String from = source.path("id").asString();
        BigDecimal before = balance(from);
        int deposits = deposits(s);
        String key = idempotencyKey();

        Res opened = open(s, "100000.00", 12, from, key);
        assertThat(opened.status()).as("%s", opened).isEqualTo(201);
        assertThat(opened.header("Idempotent-Replayed")).isEmpty();
        JsonNode fd = opened.json().path("deposit");
        String fdId = fd.path("id").asString();
        LocalDate openedOn = LocalDate.parse(fd.path("openedOn").asString());
        FdRates.Quote q = FdRates.quote(new BigDecimal("100000.00"), 12, dob(s), openedOn);

        assertThat(fd.path("type").asString()).isEqualTo("fixed-deposit");
        assertThat(fd.path("name").asString()).isEqualTo("Fixed Deposit · 12 months");
        assertThat(fd.path("balance").decimalValue()).isEqualByComparingTo("100000.00");
        assertThat(fd.path("interestRate").decimalValue()).isEqualByComparingTo(q.rate());
        assertThat(q.senior()).as("the demo customer is not a senior").isFalse();
        assertThat(q.rate()).isEqualByComparingTo("6.90");
        assertThat(fd.path("maturityDate").asString()).isEqualTo(openedOn.plusMonths(12).toString());
        assertThat(fd.path("maturityAmount").decimalValue()).isEqualByComparingTo(q.maturityAmount());
        assertThat(fd.path("nominee").asString()).isEqualTo(source.path("nominee").asString());
        assertThat(fd.path("primary").asBoolean()).isFalse();
        assertThat(opened.json().path("account").path("id").asString()).isEqualTo(from);
        assertThat(opened.json().path("account").path("balance").decimalValue())
                .isEqualByComparingTo(before.subtract(new BigDecimal("100000.00")));
        assertThat(opened.json().path("transaction").path("type").asString()).isEqualTo("debit");

        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("100000.00")));
        assertThat(balance(fdId)).isEqualByComparingTo("100000.00");
        assertThat(deposits(s)).isEqualTo(deposits + 1);
        Map<String, Object> account = jdbc.sql("""
                SELECT user_id, term_months, maturity_date, maturity_amount, interest_rate, status FROM accounts WHERE id = :id
                """).param("id", fdId).query().singleRow();
        assertThat(account.get("user_id")).isEqualTo(s.userId());
        assertThat(((Number) account.get("term_months")).intValue()).isEqualTo(12);
        assertThat((BigDecimal) account.get("maturity_amount")).isEqualByComparingTo(q.maturityAmount());
        assertThat(account.get("status")).isEqualTo("active");

        // The money out of the source and into the deposit are linked.
        String outId = opened.json().path("transaction").path("id").asString();
        Map<String, Object> out = jdbc.sql("SELECT kind, direction, amount, account_id FROM transactions WHERE id = :id")
                .param("id", outId).query().singleRow();
        assertThat(out.get("kind")).isEqualTo("DEPOSIT_FUNDING");
        assertThat(out.get("direction")).isEqualTo("debit");
        assertThat(out.get("account_id")).isEqualTo(from);
        Map<String, Object> in = jdbc.sql("""
                SELECT kind, direction, amount, account_id FROM transactions WHERE user_id = :u AND related_id = :r
                """).param("u", s.userId()).param("r", outId).query().singleRow();
        assertThat(in.get("kind")).isEqualTo("DEPOSIT_OPENING");
        assertThat(in.get("direction")).isEqualTo("credit");
        assertThat(in.get("account_id")).isEqualTo(fdId);
        assertThat((BigDecimal) in.get("amount")).isEqualByComparingTo("100000");
        assertThat(audits(s, AuditActions.DEPOSIT_OPEN)).isEqualTo(1);

        // A retry gets the same deposit back and opens no second one.
        Res retry = open(s, "100000", 12, from, key);
        assertThat(retry.status()).as("%s", retry).isEqualTo(201);
        assertThat(retry.header("Idempotent-Replayed")).contains("true");
        assertThat(retry.text()).isEqualTo(opened.text());
        Res otherTerm = open(s, "100000.00", 24, from, key);
        assertThat(otherTerm.status()).as("%s", otherTerm).isEqualTo(422);
        assertThat(otherTerm.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(deposits(s)).isEqualTo(deposits + 1);
        assertThat(balance(from)).isEqualByComparingTo(before.subtract(new BigDecimal("100000.00")));
        assertThat(audits(s, AuditActions.DEPOSIT_OPEN)).isEqualTo(1);
    }

    @Test
    void aSeniorCitizenGetsTheBonusFromTheStoredDateOfBirth() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        LocalDate born = LocalDate.now().minusYears(65);
        jdbc.sql("UPDATE customer_profiles SET dob = :dob WHERE user_id = :u").param("dob", born)
                .param("u", s.userId()).update();

        Res opened = open(s, "50000.00", 15, from, idempotencyKey());
        assertThat(opened.status()).as("%s", opened).isEqualTo(201);
        JsonNode fd = opened.json().path("deposit");
        LocalDate openedOn = LocalDate.parse(fd.path("openedOn").asString());
        FdRates.Quote q = FdRates.quote(new BigDecimal("50000.00"), 15, born, openedOn);
        assertThat(q.senior()).isTrue();
        assertThat(fd.path("interestRate").decimalValue()).isEqualByComparingTo("7.75");
        assertThat(fd.path("maturityAmount").decimalValue()).isEqualByComparingTo(q.maturityAmount());
        assertThat(jdbc.sql("""
                SELECT subtitle FROM transactions WHERE id = :id
                """).param("id", opened.json().path("transaction").path("id").asString()).query(String.class).single())
                .isEqualTo("15 months @ 7.75% p.a.");
        assertThat(jdbc.sql("""
                SELECT details FROM audit_log WHERE subject_user_id = :u AND action = :a
                """).param("u", s.userId()).param("a", AuditActions.DEPOSIT_OPEN).query(String.class).single())
                .contains(" senior");
    }

    @Test
    void aDepositThatCannotBeFundedIsNotOpened() {
        Session s = newCustomer();
        Session other = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        int deposits = deposits(s);
        int accounts = accounts(s);
        int transactions = transactions(s);
        String key = idempotencyKey();

        jdbc.sql("UPDATE accounts SET balance = 9000.00 WHERE id = :id").param("id", from).update();
        Res poor = open(s, "10000.00", 12, from, key);
        assertThat(poor.status()).as("%s", poor).isEqualTo(422);
        assertThat(poor.code()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(balance(from)).isEqualByComparingTo("9000.00");
        assertThat(keyRows(s, key)).isZero();

        String existingFd = accountOfType(s, "fixed-deposit").path("id").asString();
        BigDecimal fdBefore = balance(existingFd);
        Res fromFd = open(s, "10000.00", 12, existingFd, idempotencyKey());
        assertThat(fromFd.status()).as("%s", fromFd).isEqualTo(422);
        assertThat(fromFd.code()).isEqualTo("ACCOUNT_NOT_ELIGIBLE");
        assertThat(balance(existingFd)).isEqualByComparingTo(fdBefore);

        String theirs = primaryAccount(other).path("id").asString();
        BigDecimal theirBefore = balance(theirs);
        int theirAccounts = accounts(other);
        Res fromThem = open(s, "10000.00", 12, theirs, idempotencyKey());
        assertThat(fromThem.status()).as("%s", fromThem).isEqualTo(404);
        assertThat(balance(theirs)).isEqualByComparingTo(theirBefore);
        assertThat(accounts(other)).isEqualTo(theirAccounts);

        assertThat(deposits(s)).as("no account was opened").isEqualTo(deposits);
        assertThat(accounts(s)).isEqualTo(accounts);
        assertThat(transactions(s)).isEqualTo(transactions);

        // The released key opens the deposit once there is money.
        jdbc.sql("UPDATE accounts SET balance = 15000.00 WHERE id = :id").param("id", from).update();
        Res ok = open(s, "10000.00", 12, from, key);
        assertThat(ok.status()).as("%s", ok).isEqualTo(201);
        assertThat(balance(from)).isEqualByComparingTo("5000.00");
        assertThat(deposits(s)).isEqualTo(deposits + 1);
    }

    @Test
    void aBadRequestIsRefusedBeforeTheKeyIsStored() {
        Session s = newCustomer();
        String from = primaryAccount(s).path("id").asString();
        BigDecimal before = balance(from);
        int deposits = deposits(s);
        String key = idempotencyKey();

        Res small = open(s, "9999.99", 12, from, key);
        assertThat(small.status()).as("%s", small).isEqualTo(400);
        assertThat(small.json().path("fields").has("amount")).as("%s", small).isTrue();
        assertThat(small.field("message")).isEqualTo("The minimum deposit is ₹10,000.");
        Res big = open(s, "1000000.01", 12, from, key);
        assertThat(big.status()).as("%s", big).isEqualTo(400);
        assertThat(big.json().path("fields").has("amount")).as("%s", big).isTrue();
        for (int months : new int[] { 5, 61 }) {
            Res term = open(s, "10000.00", months, from, key);
            assertThat(term.status()).as("%d months: %s", months, term).isEqualTo(400);
            assertThat(term.json().path("fields").has("months")).as("%s", term).isTrue();
        }
        Res noAccount = open(s, "10000.00", 12, null, key);
        assertThat(noAccount.status()).as("%s", noAccount).isEqualTo(400);
        assertThat(noAccount.json().path("fields").has("fromAccountId")).as("%s", noAccount).isTrue();

        assertThat(keyRows(s, key)).isZero();
        assertThat(balance(from)).isEqualByComparingTo(before);
        assertThat(deposits(s)).isEqualTo(deposits);

        // The key was never used, so it can open a deposit now.
        Res ok = open(s, "10000.00", 6, from, key);
        assertThat(ok.status()).as("%s", ok).isEqualTo(201);
        assertThat(ok.header("Idempotent-Replayed")).isEmpty();
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private Res open(Session s, String amount, int months, String fromAccountId, String key) {
        Map<String, Object> body = new HashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("months", months);
        body.put("fromAccountId", fromAccountId);
        return api.post("/deposits").as(s).idempotencyKey(key).json(body).send();
    }

    private LocalDate dob(Session s) {
        // The column may be NULL: read it as a list, not as a required single value.
        return jdbc.sql("SELECT dob FROM customer_profiles WHERE user_id = :u").param("u", s.userId())
                .query((rs, n) -> rs.getObject("dob", LocalDate.class)).list().stream().findFirst()
                .orElse(null);
    }

    private JsonNode accountOfType(Session s, String type) {
        for (JsonNode a : snapshot(s).path("accounts").values()) {
            if (type.equals(a.path("type").asString())) {
                return a;
            }
        }
        throw new AssertionError("no " + type + " account for " + s);
    }

    private int deposits(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM accounts WHERE user_id = :u AND type = 'fixed-deposit'")
                .param("u", s.userId()).query(Integer.class).single();
    }

    private int accounts(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM accounts WHERE user_id = :u").param("u", s.userId())
                .query(Integer.class).single();
    }

    private int transactions(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :u").param("u", s.userId())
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
}
