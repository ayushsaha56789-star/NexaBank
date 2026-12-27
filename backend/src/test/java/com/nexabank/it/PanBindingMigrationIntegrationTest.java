package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.nexabank.cards.CardNumbers;
import com.nexabank.cards.CardPans;
import com.nexabank.payees.PayeeAccountBackfill;
import com.nexabank.payees.PayeeAccounts;
import com.nexabank.profile.CustomerProfile;
import com.nexabank.security.CryptoService;
import com.nexabank.security.PanBindingMigration;
import com.nexabank.security.TestCrypto;

/**
 * Schema version 6 on a database that already holds cards and PANs encrypted the old way, with
 * the key id alone as associated data: the upgrade an existing installation goes through. Runs
 * Flyway itself, on a database of its own.
 */
@ExtendWith(TestDatabase.Available.class)
class PanBindingMigrationIntegrationTest {

    private static final int CARDS = 1_005; // more than two of the migration's pages

    /** The keyring at upgrade time: t0 retired but still held, t1 active. */
    private final CryptoService crypto = TestCrypto.create(
            "t0:" + TestCrypto.key("field t0") + ",t1:" + TestCrypto.key("field t1"), "t1");

    @Test
    void bindsEveryCardNumberAndPanToItsRow() {
        DataSource ds = dataSource();
        JdbcClient jdbc = JdbcClient.create(ds);
        flyway(ds).target("5").load().migrate();

        user(jdbc, "usr_p1");
        user(jdbc, "usr_p2");
        user(jdbc, "usr_p3");
        profile(jdbc, "usr_p1", "NX00000001", TestCrypto.encryptUnbound("ABCDE1234F"));
        profile(jdbc, "usr_p2", "NX00000002", TestCrypto.encryptUnbound("t0", "field t0", "PQRSX6789Z"));
        profile(jdbc, "usr_p3", "NX00000003", null); // KYC not done yet
        Random random = new Random(11);
        List<String> numbers = new ArrayList<>();
        for (int i = 0; i < CARDS; i++) {
            String pan = CardNumbers.newPan(i % 2 == 0 ? "visa" : "rupay", random);
            numbers.add(pan);
            // Every tenth card was written under the retired key.
            String stored = i % 10 == 0 ? TestCrypto.encryptUnbound("t0", "field t0", pan)
                    : TestCrypto.encryptUnbound(pan);
            card(jdbc, cardId(i), i % 2 == 0 ? "usr_p1" : "usr_p2", stored, CardNumbers.last4(pan));
        }

        flyway(ds).target("6").load().migrate();

        assertThat(versions(jdbc)).containsExactly("1", "2", "3", "4", "5", "6");
        List<Map<String, Object>> cards = jdbc.sql("SELECT id, pan_enc FROM cards ORDER BY id").query().listOfRows();
        assertThat(cards).hasSize(CARDS);
        for (int i = 0; i < CARDS; i++) {
            String id = (String) cards.get(i).get("id");
            String stored = (String) cards.get(i).get("pan_enc");
            assertThat(id).isEqualTo(cardId(i));
            assertThat(stored).as("card %s is under the active key", id).startsWith("t1:")
                    .doesNotContain(numbers.get(i));
            // The context format is part of the stored data: changing it would strand every row.
            assertThat(crypto.decrypt(stored, "cards.pan_enc:" + id)).isEqualTo(numbers.get(i));
            assertThatThrownBy(() -> crypto.decryptUnbound(stored)).isInstanceOf(IllegalStateException.class);
        }
        assertThat(crypto.decrypt(pan(jdbc, "usr_p1"), "customer_profiles.pan_enc:usr_p1")).isEqualTo("ABCDE1234F");
        assertThat(pan(jdbc, "usr_p2")).startsWith("t1:");
        assertThat(crypto.decrypt(pan(jdbc, "usr_p2"), CustomerProfile.panContext("usr_p2"))).isEqualTo("PQRSX6789Z");
        assertThat(pan(jdbc, "usr_p3")).isNull();

        // What V6 is for: a value moved onto another customer's row no longer decrypts there.
        String first = (String) cards.get(0).get("pan_enc");
        assertThatThrownBy(() -> crypto.decrypt(first, CardPans.context(cardId(1))))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt(pan(jdbc, "usr_p1"), CustomerProfile.panContext("usr_p2")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRowThatDoesNotDecryptStopsTheUpgradeAndNothingIsWritten() {
        DataSource ds = dataSource();
        JdbcClient jdbc = JdbcClient.create(ds);
        flyway(ds).target("5").load().migrate();

        user(jdbc, "usr_q1");
        user(jdbc, "usr_q2");
        String pan = CardNumbers.newPan("visa", new Random(3));
        String before = TestCrypto.encryptUnbound(pan);
        card(jdbc, "crd_q1", "usr_q1", before, CardNumbers.last4(pan));
        String profileBefore = TestCrypto.encryptUnbound("ABCDE1234F");
        profile(jdbc, "usr_q1", "NX00000011", profileBefore);
        // Under a key the keyring doesn't hold any more.
        String lost = TestCrypto.encryptUnbound("t9", "field t9", "KLMNO2468P");
        profile(jdbc, "usr_q2", "NX00000012", lost);

        assertThatThrownBy(() -> flyway(ds).target("6").load().migrate())
                .hasStackTraceContaining("customer_profiles row usr_q2")
                .satisfies(e -> assertThat(stackTrace(e)).doesNotContain(lost).doesNotContain("KLMNO2468P"));

        assertThat(versions(jdbc)).as("V6 is not recorded as done").doesNotContain("6");
        assertThat(jdbc.sql("SELECT pan_enc FROM cards WHERE id = 'crd_q1'").query(String.class).single())
                .as("the card was rolled back with the rest").isEqualTo(before);
        assertThat(pan(jdbc, "usr_q1")).as("so was the PAN before the bad row").isEqualTo(profileBefore);

        // MySQL can't roll back DDL, so Flyway records the failure, and refuses to start until the
        // record is removed, even though this migration's own writes were rolled back.
        assertThat(jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '6'").query(Boolean.class)
                .list()).containsExactly(false);
        assertThatThrownBy(() -> flyway(ds).target("6").load().migrate())
                .hasMessageContaining("failed migration to version 6");

        // The recovery the README gives: deal with the row, remove the record, start again.
        jdbc.sql("UPDATE customer_profiles SET pan_enc = NULL WHERE user_id = 'usr_q2'").update();
        jdbc.sql("DELETE FROM flyway_schema_history WHERE version = '6' AND success = 0").update();
        flyway(ds).target("6").load().migrate();
        assertThat(versions(jdbc)).containsExactly("1", "2", "3", "4", "5", "6");
        assertThat(crypto.decrypt(jdbc.sql("SELECT pan_enc FROM cards WHERE id = 'crd_q1'").query(String.class).single(),
                CardPans.context("crd_q1"))).isEqualTo(pan);
    }

    private static DataSource dataSource() {
        TestDatabase.Target db = TestDatabase.another();
        return new DriverManagerDataSource(db.url(), db.user(), db.password());
    }

    /**
     * Flyway as the API runs it: the SQL migrations and both Java ones. The tests stop at the
     * version they check, so later migrations don't change what they see.
     */
    private FluentConfiguration flyway(DataSource ds) {
        return Flyway.configure().dataSource(ds).locations("classpath:db/migration")
                .javaMigrations(new PayeeAccountBackfill(new PayeeAccounts(crypto)), new PanBindingMigration(crypto));
    }

    private static List<String> versions(JdbcClient jdbc) {
        return jdbc.sql("SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL"
                + " ORDER BY installed_rank").query(String.class).list();
    }

    private static String cardId(int i) {
        return "crd_p" + String.format("%05d", i);
    }

    private static String pan(JdbcClient jdbc, String userId) {
        return jdbc.sql("SELECT pan_enc FROM customer_profiles WHERE user_id = :u").param("u", userId)
                .query(String.class).optional().orElse(null);
    }

    private static String stackTrace(Throwable e) {
        java.io.StringWriter out = new java.io.StringWriter();
        e.printStackTrace(new java.io.PrintWriter(out));
        return out.toString();
    }

    private static void user(JdbcClient jdbc, String id) {
        jdbc.sql("INSERT INTO users (id, email, phone, first_name, last_name, password_hash, status,"
                + " password_changed_at, created_at, updated_at) VALUES (:id, :email, '+919800000000', 'Meera',"
                + " 'Iyer', 'x', 'ACTIVE', NOW(6), NOW(6), NOW(6))")
                .param("id", id).param("email", id + "@example.com").update();
    }

    private static void profile(JdbcClient jdbc, String userId, String customerId, String panEnc) {
        jdbc.sql("INSERT INTO customer_profiles (user_id, customer_id, pan_enc, upi_handle, kyc_status, tier,"
                + " member_since, updated_at) VALUES (:u, :c, :pan, :upi, 'verified', 'Classic', CURDATE(), NOW(6))")
                .param("u", userId).param("c", customerId).param("pan", panEnc).param("upi", userId + "@nexa").update();
    }

    private static void card(JdbcClient jdbc, String id, String userId, String panEnc, String last4) {
        jdbc.sql("INSERT INTO cards (id, user_id, kind, name, network, pan_enc, last4, holder, expiry, theme,"
                + " credit_limit, daily_limit, status, created_at, updated_at) VALUES (:id, :u, 'credit',"
                + " 'NexaOne Metal', 'visa', :pan, :last4, 'MEERA IYER', '08/30', 'obsidian', 500000, 200000,"
                + " 'active', NOW(6), NOW(6))")
                .param("id", id).param("u", userId).param("pan", panEnc).param("last4", last4).update();
    }
}
