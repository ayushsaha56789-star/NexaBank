package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.config.NexaProperties;
import com.nexabank.security.CryptoService;

/**
 * Failed-sign-in counting for emails that have no account, so that they lock after the same
 * number of tries as real accounts. Without it, "locks after 5 tries" versus "never locks"
 * would tell an attacker which emails are customers.
 *
 * <p>Kept in the database (table {@code unknown_login_failures}), so it counts the same way
 * whichever instance of the API a try reaches, as a real account's lockout does. The count
 * follows {@link User#recordLoginFailure}. The email is stored only as an HMAC under the server
 * key. A row nobody has tried for {@link #KEEP} is deleted ({@link #deleteStale}); a real
 * account keeps its count longer, so someone who waits that long between tries could tell the
 * two apart, which is slow enough not to matter.
 */
@Component
public class LoginLockout {

    /** How long an email's count is kept after its last failed try. */
    public static final Duration KEEP = Duration.ofDays(30);
    private static final int CLEANUP_BATCH = 1_000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batch;
    private final CryptoService crypto;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final int maxFailures;
    private final Duration lockout;

    private record Row(int failures, Instant lockedUntil) {
    }

    public LoginLockout(DataSource dataSource, PlatformTransactionManager txManager, CryptoService crypto, Clock clock,
            NexaProperties props) {
        this.jdbc = JdbcClient.create(dataSource);
        this.batch = new JdbcTemplate(dataSource);
        this.crypto = crypto;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tx.setTimeout(10);
        this.maxFailures = props.login().maxFailures();
        this.lockout = props.login().lockout();
    }

    /** Seconds left on the lock, or 0 if not locked. */
    public long lockedFor(String email) {
        List<Row> rows = jdbc.sql("SELECT failures, locked_until FROM unknown_login_failures WHERE subject = :s")
                .param("s", subject(email))
                .query((rs, n) -> new Row(rs.getInt("failures"),
                        instant(rs.getObject("locked_until", LocalDateTime.class))))
                .list();
        Instant now = clock.instant();
        Instant until = rows.isEmpty() ? null : rows.get(0).lockedUntil();
        if (until == null || !until.isAfter(now)) {
            return 0;
        }
        return Math.max(1, Duration.between(now, until).toSeconds());
    }

    /**
     * Counts a failure; returns true if it locked the email (the count then restarts). Call it
     * outside a transaction: it commits on a connection of its own.
     */
    public boolean recordFailure(String email) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Record sign-in failures outside a transaction");
        }
        String subject = subject(email);
        return Boolean.TRUE.equals(tx.execute(status -> {
            // Creates the row if it's missing and, either way, holds its lock until commit.
            jdbc.sql("""
                    INSERT INTO unknown_login_failures (subject, failures, locked_until, updated_at)
                    VALUES (:s, 0, NULL, :now) ON DUPLICATE KEY UPDATE failures = failures
                    """)
                    .param("s", subject).param("now", utc(clock.instant())).update();
            Row row = jdbc.sql("""
                    SELECT failures, locked_until FROM unknown_login_failures WHERE subject = :s FOR UPDATE
                    """)
                    .param("s", subject)
                    .query((rs, n) -> new Row(rs.getInt("failures"),
                            instant(rs.getObject("locked_until", LocalDateTime.class))))
                    .single();
            Instant now = clock.instant();
            Instant until = row.lockedUntil() != null && !row.lockedUntil().isAfter(now) ? null : row.lockedUntil();
            int failures = row.failures() + 1;
            boolean locked = failures >= maxFailures;
            if (locked) {
                failures = 0;
                until = now.plus(lockout);
            }
            jdbc.sql("UPDATE unknown_login_failures SET failures = :f, locked_until = :until, updated_at = :now"
                    + " WHERE subject = :s")
                    .param("f", failures).param("until", until == null ? null : utc(until)).param("now", utc(now))
                    .param("s", subject).update();
            return locked;
        }));
    }

    /**
     * Deletes up to a batch of counts nobody has added to for {@link #KEEP} and that aren't
     * locking anything; returns how many went.
     */
    public int deleteStale(Instant now) {
        LocalDateTime cutoff = utc(now.minus(KEEP));
        LocalDateTime at = utc(now);
        // A plain read takes no locks; each delete locks its row by key and checks it again.
        List<Object[]> stale = jdbc.sql("SELECT subject FROM unknown_login_failures WHERE updated_at < :cutoff LIMIT "
                + CLEANUP_BATCH)
                .param("cutoff", cutoff)
                .query((rs, n) -> new Object[] { rs.getString("subject"), cutoff, at })
                .list();
        if (stale.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (int count : batch.batchUpdate("DELETE FROM unknown_login_failures WHERE subject = ? AND updated_at < ?"
                + " AND (locked_until IS NULL OR locked_until < ?)", stale)) {
            deleted += Math.max(0, count);
        }
        return deleted;
    }

    private String subject(String email) {
        return crypto.hmacHex("login-lockout", email);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }
}
