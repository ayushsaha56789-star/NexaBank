package com.nexabank.security;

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

import com.nexabank.common.ApiException;

/**
 * The rate limits that protect an account, kept in the database (table {@code rate_buckets})
 * so that every running copy of the API shares them: sign-in and registration per email, MPIN
 * and password checks per user, staff searches per staff member. Same arithmetic as the
 * in-memory {@link RateLimiter} ({@link TokenBucket}).
 *
 * <p>The key (an email or user id) is stored only as an HMAC under the server key. Each check is
 * a short transaction of its own, committed even if the request then fails, so a refused
 * request still uses up its token. It locks only its own bucket's row: the upsert takes the row
 * lock before anything else, so two checks on one bucket queue instead of deadlocking, and the
 * cleanup ({@link #deleteIdle}) deletes by primary key for the same reason.
 */
@Component
public class SharedRateLimiter {

    /** A bucket untouched for this long is full again, so its row can go: no row is a full bucket. */
    public static final Duration IDLE = Duration.ofMinutes(2);
    private static final int CLEANUP_BATCH = 1_000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batch;
    private final CryptoService crypto;
    private final Clock clock;
    private final TransactionTemplate tx;

    public SharedRateLimiter(DataSource dataSource, PlatformTransactionManager txManager, CryptoService crypto,
            Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.batch = new JdbcTemplate(dataSource);
        this.crypto = crypto;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tx.setTimeout(10);
    }

    /**
     * Takes one token from the bucket for ({@code rule}, {@code key}). Returns 0 if allowed,
     * otherwise how many seconds until a token is free.
     *
     * <p>Call it before opening a transaction: it takes a connection of its own, so inside one a
     * request would hold two, and a burst could empty the pool.
     */
    public long tryAcquire(String rule, String key, int perMinute) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Check rate limits before opening a transaction");
        }
        if (perMinute <= 0 || key == null) {
            return 0;
        }
        String subject = subject(rule, key);
        return tx.execute(status -> {
            // Creates the row if it's missing and, either way, holds its lock until commit.
            jdbc.sql("""
                    INSERT INTO rate_buckets (rule, subject, tokens, updated_at) VALUES (:rule, :subject, :tokens, :now)
                    ON DUPLICATE KEY UPDATE tokens = tokens
                    """)
                    .param("rule", rule).param("subject", subject).param("tokens", (double) perMinute)
                    .param("now", utc(clock.millis())).update();
            TokenBucket bucket = jdbc.sql("""
                    SELECT tokens, updated_at FROM rate_buckets WHERE rule = :rule AND subject = :subject FOR UPDATE
                    """)
                    .param("rule", rule).param("subject", subject)
                    .query((rs, n) -> new TokenBucket(rs.getDouble("tokens"),
                            millis(rs.getObject("updated_at", LocalDateTime.class))))
                    .single();
            TokenBucket.Taken taken = bucket.take(perMinute, clock.millis());
            jdbc.sql("""
                    UPDATE rate_buckets SET tokens = :tokens, updated_at = :at WHERE rule = :rule AND subject = :subject
                    """)
                    .param("tokens", taken.after().tokens()).param("at", utc(taken.after().lastMillis()))
                    .param("rule", rule).param("subject", subject).update();
            return taken.waitSeconds();
        });
    }

    /** Like {@link #tryAcquire} but throws 429 with Retry-After. */
    public void check(String rule, String key, int perMinute) {
        long wait = tryAcquire(rule, key, perMinute);
        if (wait > 0) {
            throw ApiException.tooManyRequests(wait);
        }
    }

    /** Deletes up to a batch of buckets idle for {@link #IDLE}; returns how many went. */
    public int deleteIdle(Instant now) {
        LocalDateTime cutoff = LocalDateTime.ofInstant(now.minus(IDLE), ZoneOffset.UTC);
        // A plain read takes no locks. Each delete then locks its row by key and checks again
        // that the bucket is still idle, so one used in the meantime stays.
        List<Object[]> idle = jdbc.sql("SELECT rule, subject FROM rate_buckets WHERE updated_at < :cutoff LIMIT "
                + CLEANUP_BATCH)
                .param("cutoff", cutoff)
                .query((rs, n) -> new Object[] { rs.getString("rule"), rs.getString("subject"), cutoff })
                .list();
        if (idle.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (int count : batch.batchUpdate(
                "DELETE FROM rate_buckets WHERE rule = ? AND subject = ? AND updated_at < ?", idle)) {
            deleted += Math.max(0, count);
        }
        return deleted;
    }

    String subject(String rule, String key) {
        return crypto.hmacHex("rate-limit:" + rule, key);
    }

    private static LocalDateTime utc(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC);
    }

    private static long millis(LocalDateTime utc) {
        return utc.toInstant(ZoneOffset.UTC).toEpochMilli();
    }
}
