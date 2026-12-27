package com.nexabank.auth;

import java.time.Clock;
import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.TxOutcome;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.CurrentUser;
import com.nexabank.security.PasswordHasher;
import com.nexabank.security.PasswordPolicy;
import com.nexabank.security.SharedRateLimiter;

/** PUT /me/password, and the password re-check used for sensitive changes. */
@Service
public class PasswordService {

    private final UserRepository users;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final SessionService sessions;
    private final SharedRateLimiter limiter;
    private final AuditService audit;
    private final SecurityAlerts alerts;
    private final Clock clock;
    private final NexaProperties props;
    private final TransactionTemplate tx;

    public PasswordService(UserRepository users, PasswordHasher hasher, PasswordPolicy policy, SessionService sessions,
            SharedRateLimiter limiter, AuditService audit, SecurityAlerts alerts, Clock clock, NexaProperties props,
            PlatformTransactionManager txManager) {
        this.users = users;
        this.hasher = hasher;
        this.policy = policy;
        this.sessions = sessions;
        this.limiter = limiter;
        this.audit = audit;
        this.alerts = alerts;
        this.clock = clock;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Changes the password and signs out every other session. */
    public void change(CurrentUser me, String currentPassword, String newPassword) {
        if (currentPassword == null || currentPassword.isEmpty()) {
            throw ApiException.invalidField("currentPassword", "Enter your current password.");
        }
        limiter.check("password-user", me.userId(), props.rateLimit().mpinPerUser());
        User plain = users.findById(me.userId()).orElseThrow(() -> ApiException.notFound("User"));
        policy.check("newPassword", newPassword, plain.getEmail(), plain.getFirstName(), plain.getLastName());
        if (newPassword.equals(currentPassword)) {
            throw ApiException.invalidField("newPassword", "Choose a password that's different from your current one.");
        }
        if (currentPassword.length() > 1024) {
            throw AuthErrors.passwordInvalid();
        }
        String newHash = hasher.hash(newPassword);
        tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(me.userId()).orElseThrow();
            ApiException refused = checkPassword(u, currentPassword, now, hasher, props, audit, alerts,
                    AuditActions.PASSWORD_CHANGE);
            if (refused != null) {
                return TxOutcome.<Void>fail(refused);
            }
            u.changePasswordHash(newHash, now);
            int ended = sessions.revokeAll(u.getId(), me.sessionId(), SessionService.REASON_PASSWORD);
            audit.record(AuditActions.PASSWORD_CHANGE, AuditService.SUCCESS, u.getId(),
                    ended + " other sessions signed out");
            alerts.send(u, "Password changed", "Your password was changed and your other devices were signed out. "
                    + "If this wasn't you, contact customer care at once.");
            return TxOutcome.<Void>ok(null);
        }).get();
    }

    /**
     * Confirms a signed-in user's password before a privileged action (a staff lock or unlock).
     * Same rules as {@link #change}: rate limited per user, and a wrong password counts toward
     * the sign-in lockout (the failure is committed before the error is thrown). {@code action}
     * is the audit action a wrong password is recorded under.
     */
    public void confirm(CurrentUser me, String password, String action) {
        if (password == null || password.isEmpty()) {
            throw ApiException.invalidField("password", "Enter your password to confirm.");
        }
        limiter.check("password-user", me.userId(), props.rateLimit().mpinPerUser());
        if (password.length() > 1024) {
            throw AuthErrors.passwordInvalid();
        }
        tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(me.userId()).orElseThrow(() -> ApiException.notFound("User"));
            ApiException refused = checkPassword(u, password, now, hasher, props, audit, alerts, action);
            return refused == null ? TxOutcome.<Void>ok(null) : TxOutcome.<Void>fail(refused);
        }).get();
    }

    /**
     * Re-checks the password of a signed-in user, on a locked user row. A wrong password counts
     * toward the sign-in lockout; while sign-in is locked the check is refused. Returns the
     * error to throw after the commit, or null if the password is right.
     */
    static ApiException checkPassword(User u, String password, Instant now, PasswordHasher hasher,
            NexaProperties props, AuditService audit, SecurityAlerts alerts, String action) {
        if (u.isLoginLocked(now)) {
            hasher.dummyMatch(password);
            return AuthErrors.accountLocked(u.loginLockSecondsLeft(now));
        }
        if (hasher.matches(password, u.getPasswordHash())) {
            return null;
        }
        boolean locked = u.recordLoginFailure(props.login().maxFailures(), props.login().lockout(), now);
        audit.record(action, AuditService.FAILURE, u.getId(), "wrong password");
        if (locked) {
            audit.record(AuditActions.LOGIN_LOCKED, AuditService.DENIED, u.getId(),
                    "sign-in locked after wrong passwords in a signed-in session");
            alerts.send(u, "Sign-in locked", "Sign-in was locked for " + AuthErrors.minutes(
                    props.login().lockout().toSeconds()) + " after too many wrong passwords. If this wasn't you, "
                    + "contact customer care.");
            return AuthErrors.accountLocked(props.login().lockout().toSeconds());
        }
        return AuthErrors.passwordInvalid();
    }
}
