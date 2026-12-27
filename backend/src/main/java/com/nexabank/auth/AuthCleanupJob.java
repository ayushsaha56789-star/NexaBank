package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.IntSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.common.IdempotencyService;
import com.nexabank.security.SharedRateLimiter;

/**
 * Deletes one-time codes, step-up tokens and refresh tokens that can no longer be used. Rotated
 * refresh tokens are kept until their session's absolute expiry, for reuse detection. Also
 * removes idempotency keys older than 24 hours, rate-limit buckets that have filled up again,
 * and failed-sign-in counts for unknown emails that nobody has tried for 30 days.
 */
@Component
class AuthCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(AuthCleanupJob.class);
    private static final Duration KEEP = Duration.ofHours(1);
    /** Batches per run for the counters, so a backlog is cleared without one run holding on forever. */
    private static final int MAX_ROUNDS = 100;

    private final OtpChallengeRepository challenges;
    private final StepUpTokenRepository stepUps;
    private final RefreshTokenRepository refreshTokens;
    private final IdempotencyService idempotency;
    private final SharedRateLimiter limits;
    private final LoginLockout unknownLockout;
    private final Clock clock;
    private final TransactionTemplate tx;

    AuthCleanupJob(OtpChallengeRepository challenges, StepUpTokenRepository stepUps,
            RefreshTokenRepository refreshTokens, IdempotencyService idempotency, SharedRateLimiter limits,
            LoginLockout unknownLockout, Clock clock, PlatformTransactionManager txManager) {
        this.challenges = challenges;
        this.stepUps = stepUps;
        this.refreshTokens = refreshTokens;
        this.idempotency = idempotency;
        this.limits = limits;
        this.unknownLockout = unknownLockout;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
    }

    @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT15M")
    void run() {
        Instant now = clock.instant();
        try {
            int otp = tx.execute(s -> challenges.deleteExpired(now.minus(KEEP)));
            int up = tx.execute(s -> stepUps.deleteExpired(now.minus(KEEP)));
            int rt = tx.execute(s -> refreshTokens.deleteExpired(now));
            int keys = tx.execute(s -> idempotency.deleteExpired(now));
            int buckets = inRounds(() -> tx.execute(s -> limits.deleteIdle(now)));
            int unknown = inRounds(() -> tx.execute(s -> unknownLockout.deleteStale(now)));
            if (otp + up + rt + keys + buckets + unknown > 0) {
                log.info("Cleanup removed {} codes, {} step-up tokens, {} refresh tokens, {} idempotency keys, {} rate"
                        + " buckets, {} unknown-email counts", otp, up, rt, keys, buckets, unknown);
            }
        } catch (RuntimeException e) {
            log.warn("Auth cleanup failed: {}", e.getClass().getSimpleName());
        }
    }

    /** Runs one batch at a time, each in its own transaction, until one removes nothing. */
    private static int inRounds(IntSupplier round) {
        int total = 0;
        for (int i = 0; i < MAX_ROUNDS; i++) {
            int n = round.getAsInt();
            if (n == 0) {
                break;
            }
            total += n;
        }
        return total;
    }
}
