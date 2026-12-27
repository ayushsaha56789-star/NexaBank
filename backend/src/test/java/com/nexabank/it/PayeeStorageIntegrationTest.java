package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;
import com.nexabank.payees.PayeeAccounts;
import com.nexabank.payees.PayeeRepository;

/** Payee account numbers at rest: encrypted, hashed for the duplicate check, masked for the app. */
class PayeeStorageIntegrationTest extends IntegrationTestBase {

    private static final String IFSC = "UBIN0531234";

    @Autowired
    private PayeeAccounts accounts;
    @Autowired
    private PayeeRepository payees;

    @Test
    void theBackfillRanAsPartOfTheSchema() {
        // Spring Boot passes the PayeeAccountBackfill bean to Flyway; without it V4 would be missing.
        assertThat(jdbc.sql("SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL"
                + " ORDER BY installed_rank").query(String.class).list()).contains("3", "4", "5");
    }

    @Test
    void aNewPayeesNumberIsStoredOnlyEncryptedHashedAndMasked() {
        Session s = newCustomer();
        String number = accountNumber();

        Res added = add(s, number);
        assertThat(added.status()).as("%s", added).isEqualTo(201);
        String masked = "X".repeat(number.length() - 4) + number.substring(number.length() - 4);
        assertThat(added.field("accountNumber")).isEqualTo(masked);
        assertThat(added.text()).doesNotContain(number);

        String id = added.field("id");
        Map<String, Object> row = jdbc.sql("SELECT * FROM payees WHERE id = :id").param("id", id).query().singleRow();
        assertThat(row.values()).as("no column holds the number").noneMatch(v -> v != null && v.toString().contains(number));
        assertThat(row.get("account_masked")).isEqualTo(masked);
        assertThat(row.get("account_hash")).isEqualTo(accounts.hash(s.userId(), number));
        assertThat(accounts.reveal(payees.findById(id).orElseThrow())).isEqualTo(number);
        assertThat(api.get("/payees").as(s).send().text()).doesNotContain(number).contains(masked);
    }

    @Test
    void theSameAccountCanBeSavedOncePerCustomerAndByOtherCustomers() {
        Session s = newCustomer();
        String number = accountNumber();
        assertThat(add(s, number).status()).isEqualTo(201);

        Res again = add(s, number);
        assertThat(again.status()).as("%s", again).isEqualTo(409);
        assertThat(again.code()).isEqualTo("PAYEE_EXISTS");

        Session other = newCustomer();
        Res theirs = add(other, number);
        assertThat(theirs.status()).as("%s", theirs).isEqualTo(201);
        List<String> hashes = jdbc.sql("SELECT DISTINCT account_hash FROM payees WHERE account_masked = :m"
                + " AND user_id IN (:a, :b)").param("m", theirs.field("accountNumber"))
                .param("a", s.userId()).param("b", other.userId()).query(String.class).list();
        assertThat(hashes).as("the two customers' rows can't be linked by hash").hasSize(2);
    }

    @Test
    void theDemoPayeesAreSealedToo() {
        Session s = newCustomer();
        List<String> ids = jdbc.sql("SELECT id FROM payees WHERE user_id = :u").param("u", s.userId())
                .query(String.class).list();

        assertThat(ids).isNotEmpty();
        for (String id : ids) {
            var payee = payees.findById(id).orElseThrow();
            String number = accounts.reveal(payee);
            assertThat(number).matches("[0-9]{9,18}");
            assertThat(payee.getAccountMasked()).endsWith(number.substring(number.length() - 4));
            assertThat(payee.getAccountHash()).isEqualTo(accounts.hash(s.userId(), number));
        }
    }

    private Res add(Session s, String number) {
        return api.post("/payees").as(s)
                .json(Map.of("name", "Farah Khan", "bank", "Union Bank", "accountNumber", number, "ifsc", IFSC))
                .send();
    }

    private static String accountNumber() {
        return String.valueOf(ThreadLocalRandom.current().nextLong(100_000_000_000L, 999_999_999_999L));
    }
}
