package com.nexabank.security;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.UnaryOperator;

import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.nexabank.cards.CardPans;
import com.nexabank.profile.CustomerProfile;

/**
 * Schema version 6: binds every stored card number ({@code cards.pan_enc}) and PAN
 * ({@code customer_profiles.pan_enc}) to its row. Before V6 their associated data was the key id
 * alone, so someone with write access to the database could swap two customers' values unnoticed.
 * Each value is decrypted as before and encrypted again under the active key with its row's
 * context ({@link CardPans#context}, {@link CustomerProfile#panContext}), which also moves values
 * under a retired key onto the active one.
 *
 * <p>Like {@code PayeeAccountBackfill} (V4), a Spring bean that Spring Boot hands to Flyway, so it
 * must not depend on JPA. It runs in Flyway's transaction: if any row fails, none of its writes
 * are kept, but on MySQL Flyway still records the failure, and every start refuses to run until
 * that record is deleted (see the README's upgrade notes). Every running copy of the API must be
 * stopped first: an older version would write values the new one refuses.
 */
@Component
public class PanBindingMigration implements JavaMigration {

    private static final Logger log = LoggerFactory.getLogger(PanBindingMigration.class);

    static final MigrationVersion VERSION = MigrationVersion.fromVersion("6");
    private static final int BATCH = 500;

    private final CryptoService crypto;

    public PanBindingMigration(CryptoService crypto) {
        this.crypto = crypto;
    }

    @Override
    public MigrationVersion getVersion() {
        return VERSION;
    }

    @Override
    public String getDescription() {
        return "Bind card numbers and PANs to their rows";
    }

    @Override
    public Integer getChecksum() {
        return null;
    }

    @Override
    public boolean canExecuteInTransaction() {
        return true;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        int cards = rebind(connection, "cards", "id", CardPans::context);
        int pans = rebind(connection, "customer_profiles", "user_id", CustomerProfile::panContext);
        log.info("Bound {} card numbers and {} PANs to their rows", cards, pans);
    }

    /** {@code table} and {@code idColumn} are the constants above, never input. */
    private int rebind(Connection connection, String table, String idColumn, UnaryOperator<String> contextOf)
            throws SQLException {
        int total = 0;
        String lastId = "";
        // Paged by id, so every row is read once and the loop ends.
        try (PreparedStatement select = connection.prepareStatement("SELECT " + idColumn + ", pan_enc FROM " + table
                + " WHERE pan_enc IS NOT NULL AND " + idColumn + " > ? ORDER BY " + idColumn + " LIMIT " + BATCH);
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + table + " SET pan_enc = ? WHERE " + idColumn + " = ? AND pan_enc = ?")) {
            while (true) {
                int batch = 0;
                select.setString(1, lastId);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        String id = rows.getString(1);
                        String stored = rows.getString(2);
                        lastId = id;
                        update.setString(1, crypto.encrypt(open(table, id, stored), contextOf.apply(id)));
                        update.setString(2, id);
                        update.setString(3, stored);
                        update.addBatch();
                        batch++;
                    }
                }
                if (batch == 0) {
                    break;
                }
                for (int count : update.executeBatch()) {
                    // 0 means the row changed since it was read: something else is writing.
                    if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                        throw new IllegalStateException("A row of " + table + " changed while it was being"
                                + " re-encrypted. Stop every other copy of the API and start this one again.");
                    }
                }
                total += batch;
            }
        }
        return total;
    }

    private String open(String table, String id, String stored) {
        try {
            return crypto.decryptUnbound(stored);
        } catch (IllegalStateException e) {
            // The row id names the row to look at; the value itself is never logged.
            throw new IllegalStateException("The encrypted value in " + table + " row " + id + " can't be decrypted"
                    + " with nexa.crypto.field-keys. Is a retired key missing from the keyring?", e);
        }
    }
}
