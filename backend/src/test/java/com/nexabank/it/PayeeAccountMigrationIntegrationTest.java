package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.nexabank.payees.PayeeAccountBackfill;
import com.nexabank.payees.PayeeAccounts;
import com.nexabank.security.CryptoService;
import com.nexabank.security.TestCrypto;

/**
 * Schema versions 3 to 5 on a database that already holds payees with plain-text account numbers:
 * the upgrade an existing installation goes through. Runs Flyway itself, on a database of its own.
 */
@ExtendWith(TestDatabase.Available.class)
class PayeeAccountMigrationIntegrationTest {

    private static final int PAYEES = 1_005; // more than two of the backfill's pages
    private static final String IFSC = "UBIN0531234";

    private final CryptoService crypto = TestCrypto.create();
    private final PayeeAccounts accounts = new PayeeAccounts(crypto);

    @Test
    void encryptsTheNumbersOfExistingPayeesThenDropsThePlainColumn() {
        TestDatabase.Target db = TestDatabase.another();
        DriverManagerDataSource ds = new DriverManagerDataSource(db.url(), db.user(), db.password());
        JdbcClient jdbc = JdbcClient.create(ds);
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target("3").load().migrate();

        user(jdbc, "usr_m1");
        user(jdbc, "usr_m2");
        List<String> numbers = new ArrayList<>();
        for (int i = 0; i < PAYEES; i++) {
            numbers.add(String.valueOf(501_000_000_000L + i * 7919L));
            payee(jdbc, "pay_m" + String.format("%05d", i), "usr_m1", numbers.get(i));
        }
        // Another customer who pays the first of the same accounts.
        payee(jdbc, "pay_n00001", "usr_m2", numbers.get(0));

        Flyway.configure().dataSource(ds).locations("classpath:db/migration")
                .javaMigrations(new PayeeAccountBackfill(accounts)).target("5").load().migrate();

        assertThat(jdbc.sql("SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL"
                + " ORDER BY installed_rank").query(String.class).list()).containsExactly("1", "2", "3", "4", "5");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE()"
                + " AND table_name = 'payees' AND column_name = 'account_number'").query(Integer.class).single())
                .as("the plain-text column is gone").isZero();
        assertThat(jdbc.sql("SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                + " AND table_name = 'payees' AND column_name LIKE 'account%' AND is_nullable = 'NO'")
                .query(String.class).list()).containsExactlyInAnyOrder("account_enc", "account_hash", "account_masked");

        List<Map<String, Object>> rows = jdbc.sql("SELECT * FROM payees WHERE user_id = 'usr_m1' ORDER BY id")
                .query().listOfRows();
        assertThat(rows).hasSize(PAYEES);
        for (int i = 0; i < PAYEES; i++) {
            Map<String, Object> row = rows.get(i);
            String number = numbers.get(i);
            String id = (String) row.get("id");
            assertThat(row.values()).as("payee %s stores no plain number", id)
                    .noneMatch(v -> v != null && v.toString().contains(number));
            // The context format is part of the stored data: changing it would strand every row.
            assertThat(crypto.decrypt((String) row.get("account_enc"), "payees.account_enc:" + id)).isEqualTo(number);
            assertThat(row.get("account_hash")).isEqualTo(accounts.hash("usr_m1", number));
            assertThat(row.get("account_masked")).isEqualTo("XXXXXXXX" + number.substring(number.length() - 4));
        }
        Map<String, Object> other = jdbc.sql("SELECT * FROM payees WHERE id = 'pay_n00001'").query().singleRow();
        assertThat(other.get("account_hash")).as("a hash can't link two customers' payees")
                .isNotEqualTo(rows.get(0).get("account_hash"));

        // The duplicate check is now on the hash.
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO payees (id, user_id, name, bank, account_enc, account_hash,"
                + " account_masked, ifsc, created_at, updated_at) VALUES ('pay_dup', 'usr_m1', 'Farah Khan',"
                + " 'Union Bank', 'x', :hash, 'x', :ifsc, NOW(6), NOW(6))")
                .param("hash", rows.get(0).get("account_hash")).param("ifsc", IFSC).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static void user(JdbcClient jdbc, String id) {
        jdbc.sql("INSERT INTO users (id, email, phone, first_name, last_name, password_hash, status,"
                + " password_changed_at, created_at, updated_at) VALUES (:id, :email, '+919800000000', 'Meera',"
                + " 'Iyer', 'x', 'ACTIVE', NOW(6), NOW(6), NOW(6))")
                .param("id", id).param("email", id + "@example.com").update();
    }

    private static void payee(JdbcClient jdbc, String id, String userId, String number) {
        jdbc.sql("INSERT INTO payees (id, user_id, name, bank, account_number, ifsc, favourite, created_at,"
                + " updated_at) VALUES (:id, :user, 'Farah Khan', 'Union Bank', :number, :ifsc, FALSE, NOW(6), NOW(6))")
                .param("id", id).param("user", userId).param("number", number).param("ifsc", IFSC).update();
    }
}
