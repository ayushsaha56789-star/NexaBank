package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.common.IdempotencyService;

/**
 * Deletes one-time codes, step-up tokens and refresh tokens that can no longer be used. Rotated
 * refresh tokens are kept until their session's absolute expiry, for reuse detection. Also
 * removes idempotency keys older than 24 hours.
 */
@Component
class AuthCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(AuthCleanupJob.class);
    private static final Duration KEEP = Duration.ofHours(1);

    private final OtpChallengeRepository challenges;
    private final StepUpTokenRepository stepUps;
    private final RefreshTokenRepository refreshTokens;
    private final IdempotencyService idempotency;
    private final Clock clock;
    private final TransactionTemplate tx;

    AuthCleanupJob(OtpChallengeRepository challenges, StepUpTokenRepository stepUps,
            RefreshTokenRepository refreshTokens, IdempotencyService idempotency, Clock clock,
            PlatformTransactionManager txManager) {
        this.challenges = challenges;
        this.stepUps = stepUps;
        this.refreshTokens = refreshTokens;
        this.idempotency = idempotency;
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
            if (otp + up + rt + keys > 0) {
                log.info("Cleanup removed {} codes, {} step-up tokens, {} refresh tokens, {} idempotency keys", otp, up,
                        rt, keys);
            }
        } catch (RuntimeException e) {
            log.warn("Auth cleanup failed: {}", e.getClass().getSimpleName());
        }
    }
}
