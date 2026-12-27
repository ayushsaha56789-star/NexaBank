package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.auth.LoginLockout;
import com.nexabank.config.NexaProperties;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;
import com.nexabank.security.CryptoService;
import com.nexabank.security.SharedRateLimiter;

/**
 * The limits that protect an account are kept in the database, so they hold across every
 * running copy of the API. A second instance is played by a second {@link SharedRateLimiter} or
 * {@link LoginLockout} on the same database.
 */
class SharedLimitsIntegrationTest extends IntegrationTestBase {

    @Autowired
    private SharedRateLimiter limiter;
    @Autowired
    private LoginLockout lockout;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private PlatformTransactionManager txManager;
    @Autowired
    private CryptoService crypto;
    @Autowired
    private NexaProperties props;

    @Test
    void twoInstancesShareOneAllowance() {
        SharedRateLimiter other = new SharedRateLimiter(dataSource, txManager, crypto, clock);
        String key = uniqueEmail();
        for (int i = 0; i < 6; i++) {
            SharedRateLimiter instance = i % 2 == 0 ? limiter : other;
            assertThat(instance.tryAcquire("it-shared", key, 6)).as("request %d", i + 1).isZero();
        }
        assertThat(limiter.tryAcquire("it-shared", key, 6)).as("the seventh, on the first").isPositive();
        assertThat(other.tryAcquire("it-shared", key, 6)).as("and on the second").isPositive();

        clock.advance(Duration.ofMinutes(1));
        assertThat(other.tryAcquire("it-shared", key, 6)).as("a minute later").isZero();
    }

    @Test
    void checksAtTheSameMomentOnTwoInstancesAllowNoMoreThanTheLimit() throws Exception {
        SharedRateLimiter other = new SharedRateLimiter(dataSource, txManager, crypto, clock);
        String key = uniqueEmail();
        int limit = 20;
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Long>> results = new ArrayList<>();
        long began = System.nanoTime();
        try {
            for (int i = 0; i < 64; i++) {
                SharedRateLimiter instance = i % 2 == 0 ? limiter : other;
                results.add(pool.submit(() -> {
                    start.await();
                    return instance.tryAcquire("it-race", key, limit);
                }));
            }
            start.countDown();
            int allowed = 0;
            for (Future<Long> r : results) {
                // A deadlock or lock timeout would surface here as an exception.
                if (r.get(30, TimeUnit.SECONDS) == 0) {
                    allowed++;
                }
            }
            long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began);
            // The bucket refills by one every 3 s while the requests run.
            assertThat(allowed).isBetween(limit, limit + (int) (seconds / 3) + 1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aCheckInsideATransactionIsRefused() {
        // It would hold a second connection for the length of the request.
        TransactionTemplate outer = new TransactionTemplate(txManager);
        String key = uniqueEmail();
        assertThatThrownBy(() -> outer.executeWithoutResult(s -> limiter.tryAcquire("it-tx", key, 5)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> outer.executeWithoutResult(s -> lockout.recordFailure(key)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM rate_buckets WHERE rule = 'it-tx'").query(Integer.class).single())
                .isZero();
    }

    @Test
    void signInAttemptsAreCountedPerEmailWithoutStoringTheEmail() {
        String email = uniqueEmail();
        for (int i = 0; i < props.rateLimit().loginPerEmail(); i++) {
            Res r = api.post("/auth/login").json(Map.of("email", email, "password", "Wrong#Pass2027")).send();
            assertThat(r.status()).as("attempt %d: %s", i + 1, r).isIn(400, 423);
        }
        Res limited = api.post("/auth/login").json(Map.of("email", email, "password", "Wrong#Pass2027")).send();
        assertThat(limited.status()).as("%s", limited).isEqualTo(429);
        assertThat(limited.code()).isEqualTo("RATE_LIMITED");
        assertThat(limited.header("Retry-After")).isPresent();

        assertThat(jdbc.sql("SELECT COUNT(*) FROM rate_buckets WHERE rule = 'login-email' AND subject = :s")
                .param("s", crypto.hmacHex("rate-limit:login-email", email)).query(Integer.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM rate_buckets WHERE subject LIKE '%@%'").query(Integer.class).single())
                .isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM unknown_login_failures WHERE subject LIKE '%@%'")
                .query(Integer.class).single()).isZero();
    }

    @Test
    void anUnknownEmailLocksAfterAsManyTriesAsARealOneWhicheverInstanceItReaches() {
        Session real = newCustomer();
        String unknown = uniqueEmail();
        List<String> realAnswers = new ArrayList<>();
        List<String> unknownAnswers = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            realAnswers.add(answer(api.post("/auth/login").json(Map.of("email", real.email(), "password",
                    "Wrong#Pass2027")).send()));
            unknownAnswers.add(answer(api.post("/auth/login").json(Map.of("email", unknown, "password",
                    "Wrong#Pass2027")).send()));
        }
        assertThat(unknownAnswers).as("the same answers, lockout included").isEqualTo(realAnswers)
                .contains("423 ACCOUNT_LOCKED");

        // Another instance sees the lock, and the row holds no email.
        LoginLockout other = new LoginLockout(dataSource, txManager, crypto, clock, props);
        assertThat(other.lockedFor(unknown)).isPositive();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM unknown_login_failures WHERE subject = :s AND locked_until IS NOT NULL")
                .param("s", crypto.hmacHex("login-lockout", unknown)).query(Integer.class).single()).isEqualTo(1);

        clock.advance(Duration.ofMinutes(16));
        Res after = api.post("/auth/login").json(Map.of("email", unknown, "password", "Wrong#Pass2027")).send();
        assertThat(answer(after)).as("after the lockout").isEqualTo("400 BAD_CREDENTIALS");
        assertThat(other.lockedFor(unknown)).isZero();
    }

    @Test
    void idleBucketsAndOldCountsAreCleanedUp() {
        String key = uniqueEmail();
        String email = uniqueEmail();
        assertThat(limiter.tryAcquire("it-cleanup", key, 5)).isZero();
        assertThat(lockout.recordFailure(email)).isFalse();
        Instant now = clock.instant();

        deleteIdle(now);
        assertThat(bucketRows(key)).as("still in use").isEqualTo(1);
        deleteIdle(now.plus(SharedRateLimiter.IDLE).plusSeconds(1));
        assertThat(bucketRows(key)).as("full again, so gone").isZero();
        assertThat(limiter.tryAcquire("it-cleanup", key, 5)).as("and a missing row is a full bucket").isZero();

        deleteStale(now.plus(LoginLockout.KEEP).minusSeconds(60));
        assertThat(failureRows(email)).as("kept for 30 days").isEqualTo(1);
        deleteStale(now.plus(LoginLockout.KEEP).plusSeconds(1));
        assertThat(failureRows(email)).isZero();
    }

    private static String answer(Res r) {
        return r.status() + " " + r.code();
    }

    /** As the cleanup job does: a batch at a time until nothing is left. */
    private void deleteIdle(Instant at) {
        while (limiter.deleteIdle(at) > 0) {
            // next batch
        }
    }

    private void deleteStale(Instant at) {
        while (lockout.deleteStale(at) > 0) {
            // next batch
        }
    }

    private int bucketRows(String key) {
        return jdbc.sql("SELECT COUNT(*) FROM rate_buckets WHERE rule = 'it-cleanup' AND subject = :s")
                .param("s", crypto.hmacHex("rate-limit:it-cleanup", key)).query(Integer.class).single();
    }

    private int failureRows(String email) {
        return jdbc.sql("SELECT COUNT(*) FROM unknown_login_failures WHERE subject = :s")
                .param("s", crypto.hmacHex("login-lockout", email)).query(Integer.class).single();
    }
}
