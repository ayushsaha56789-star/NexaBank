package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.Money;
import com.nexabank.common.TxOutcome;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.CurrentUser;
import com.nexabank.security.PasswordHasher;
import com.nexabank.security.SharedRateLimiter;

/**
 * The 4-digit MPIN that confirms payments and card actions.
 *
 * <p>Checked on the server only, against a peppered Argon2id hash, with the user row locked so
 * parallel guesses are counted one by one: 3 wrong entries lock it for an hour. Verifying
 * returns a short-lived step-up token for one purpose ({@link StepUpService}).
 */
@Service
public class MpinService {

    private final UserRepository users;
    private final PasswordHasher hasher;
    private final StepUpService stepUp;
    private final SharedRateLimiter limiter;
    private final AuditService audit;
    private final SecurityAlerts alerts;
    private final Clock clock;
    private final NexaProperties props;
    private final TransactionTemplate tx;

    public MpinService(UserRepository users, PasswordHasher hasher, StepUpService stepUp, SharedRateLimiter limiter,
            AuditService audit, SecurityAlerts alerts, Clock clock, NexaProperties props,
            PlatformTransactionManager txManager) {
        this.users = users;
        this.hasher = hasher;
        this.stepUp = stepUp;
        this.limiter = limiter;
        this.audit = audit;
        this.alerts = alerts;
        this.clock = clock;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /** POST /me/mpin/verify: checks the MPIN and issues a step-up token for {@code purpose}. */
    public AuthViews.StepUpView verify(CurrentUser me, String mpin, String rawPurpose) {
        StepUpPurpose purpose = StepUpPurpose.parse("purpose", rawPurpose);
        String pin = MpinRules.require("mpin", mpin);
        limiter.check("mpin-user", me.userId(), props.rateLimit().mpinPerUser());
        return tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(me.userId()).orElseThrow();
            ApiException refused = check(u, pin, now, "verify for " + purpose.name());
            if (refused != null) {
                return TxOutcome.<AuthViews.StepUpView>fail(refused);
            }
            audit.record(AuditActions.MPIN_VERIFY, AuditService.SUCCESS, u.getId(), "purpose " + purpose.name());
            return TxOutcome.ok(stepUp.issue(u.getId(), me.sessionId(), purpose, now));
        }).get();
    }

    /** PUT /me/mpin: change it, proving the current one (same counter and lock as verify). */
    public void change(CurrentUser me, String currentMpin, String newMpin) {
        String current = MpinRules.require("currentMpin", currentMpin);
        String next = MpinRules.requireNew("newMpin", newMpin);
        if (current.equals(next)) {
            throw ApiException.invalidField("newMpin", "Choose an MPIN that's different from your current one.");
        }
        limiter.check("mpin-user", me.userId(), props.rateLimit().mpinPerUser());
        String newHash = hasher.hashMpin(me.userId(), next);
        tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(me.userId()).orElseThrow();
            ApiException refused = check(u, current, now, "change");
            if (refused != null) {
                return TxOutcome.<Void>fail(refused);
            }
            u.setMpinHash(newHash, now);
            audit.record(AuditActions.MPIN_CHANGE, AuditService.SUCCESS, u.getId(), null);
            alerts.send(u, "MPIN changed", "Your MPIN was changed. If this wasn't you, reset it with your "
                    + "password and change your password.");
            return TxOutcome.<Void>ok(null);
        }).get();
    }

    /**
     * POST /me/mpin: set a first MPIN, or reset a forgotten or locked one, with the account
     * password. A wrong password counts toward the sign-in lockout. A reset proves only the
     * password, so it starts a cooling period in which payments out are held to a small total
     * ({@link com.nexabank.ledger.OutboundLimits}).
     */
    public void set(CurrentUser me, String password, String newMpin) {
        if (password == null || password.isEmpty()) {
            throw ApiException.invalidField("password", "Enter your password.");
        }
        String next = MpinRules.requireNew("newMpin", newMpin);
        limiter.check("mpin-user", me.userId(), props.rateLimit().mpinPerUser());
        if (password.length() > 1024) {
            throw AuthErrors.passwordInvalid();
        }
        String newHash = hasher.hashMpin(me.userId(), next);
        tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(me.userId()).orElseThrow();
            ApiException refused = PasswordService.checkPassword(u, password, now, hasher, props, audit, alerts,
                    AuditActions.MPIN_SET);
            if (refused != null) {
                return TxOutcome.<Void>fail(refused);
            }
            boolean reset = u.hasMpin();
            u.setMpinHash(newHash, now);
            if (reset) {
                u.recordMpinReset(now);
            }
            audit.record(AuditActions.MPIN_SET, AuditService.SUCCESS, u.getId(), reset ? "reset" : "first MPIN");
            alerts.send(u, reset ? "MPIN reset" : "MPIN set", reset
                    ? "Your MPIN was reset with your password. For the next " + hours(props.limits().mpinResetWindow())
                            + ", payments out of NexaBank are limited to " + Money.format(props.limits().mpinResetTotal())
                            + ". If this wasn't you, change your password now."
                    : "Your MPIN is set. You'll use it to confirm payments and card actions.");
            return TxOutcome.<Void>ok(null);
        }).get();
    }

    /** Checks an MPIN on a locked user row; counts a failure. Returns the error to throw, or null. */
    private ApiException check(User u, String pin, Instant now, String what) {
        if (!u.hasMpin()) {
            return AuthErrors.mpinNotSet();
        }
        if (u.isMpinLocked(now)) {
            audit.record(AuditActions.MPIN_VERIFY, AuditService.DENIED, u.getId(), what + " while locked");
            return AuthErrors.mpinLocked(u.mpinLockSecondsLeft(now));
        }
        if (hasher.matchesMpin(u.getId(), pin, u.getMpinHash())) {
            u.recordMpinSuccess(now);
            return null;
        }
        int max = props.mpin().maxFailures();
        boolean locked = u.recordMpinFailure(max, props.mpin().lockout(), now);
        audit.record(AuditActions.MPIN_VERIFY, AuditService.FAILURE, u.getId(), what + ", wrong MPIN");
        if (locked) {
            audit.record(AuditActions.MPIN_LOCKED, AuditService.DENIED, u.getId(),
                    "locked for " + props.mpin().lockout().toMinutes() + " minutes");
            alerts.send(u, "MPIN locked", "Your MPIN was locked after " + max + " wrong attempts. You can reset it "
                    + "with your password in Settings.");
            return AuthErrors.mpinLocked(props.mpin().lockout().toSeconds());
        }
        return AuthErrors.mpinInvalid(u.mpinAttemptsLeft(max));
    }

    private static String hours(Duration d) {
        long h = d.toHours();
        return h == 1 ? "hour" : h + " hours";
    }
}
