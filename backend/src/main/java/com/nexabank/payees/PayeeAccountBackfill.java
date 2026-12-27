package com.nexabank.payees;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Schema version 4: encrypts the account number of every payee saved before version 3, into the
 * columns V3 added (see {@link PayeeAccounts}). V5 then drops the plain-text column.
 *
 * <p>A Java migration because it needs the field keys. Spring Boot hands Flyway every
 * {@link JavaMigration} bean, so this one must not depend on JPA, which starts after Flyway. It
 * lives outside {@code db.migration} so that Flyway's own classpath scan doesn't find it a second
 * time. It runs in Flyway's transaction: if it fails, none of its writes are kept, but on MySQL
 * Flyway still records the failure, and every start refuses to run until that record is deleted
 * (see the README's upgrade notes).
 */
@Component
public class PayeeAccountBackfill implements JavaMigration {

    private static final Logger log = LoggerFactory.getLogger(PayeeAccountBackfill.class);

    static final MigrationVersion VERSION = MigrationVersion.fromVersion("4");
    private static final int BATCH = 500;

    private final PayeeAccounts accounts;

    public PayeeAccountBackfill(PayeeAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public MigrationVersion getVersion() {
        return VERSION;
    }

    @Override
    public String getDescription() {
        return "Encrypt payee accounts";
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
        int total = 0;
        String lastId = "";
        // Paged by id, so it ends even if an update were lost.
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id, user_id, account_number FROM payees WHERE account_enc IS NULL AND id > ?"
                        + " ORDER BY id LIMIT " + BATCH);
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE payees SET account_enc = ?, account_hash = ?, account_masked = ?"
                                + " WHERE id = ? AND account_enc IS NULL")) {
            while (true) {
                int batch = 0;
                select.setString(1, lastId);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        String id = rows.getString(1);
                        lastId = id;
                        PayeeAccounts.Sealed sealed = accounts.seal(id, rows.getString(2), rows.getString(3));
                        update.setString(1, sealed.encrypted());
                        update.setString(2, sealed.hash());
                        update.setString(3, sealed.masked());
                        update.setString(4, id);
                        update.addBatch();
                        batch++;
                    }
                }
                if (batch == 0) {
                    break;
                }
                for (int count : update.executeBatch()) {
                    // 0 would mean something else is writing payees during the migration. A
                    // driver that rewrites batches reports SUCCESS_NO_INFO; V5 still checks.
                    if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                        throw new IllegalStateException("A payee changed while its account number was being"
                                + " encrypted; start the API again to finish the migration");
                    }
                }
                total += batch;
            }
        }
        log.info("Encrypted the account numbers of {} saved payees", total);
    }
}
