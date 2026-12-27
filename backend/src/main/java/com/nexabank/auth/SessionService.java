package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.ClientInfo;
import com.nexabank.common.Ids;
import com.nexabank.common.TxOutcome;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.CryptoService;
import com.nexabank.security.CurrentUser;
import com.nexabank.security.JwtService;

/**
 * Server-side sessions behind the access tokens, and the rotating refresh tokens.
 *
 * <ul>
 *   <li>A session ends after 30 minutes without activity, 12 hours after sign-in, on sign-out,
 *       on revoke, on a password change or when the bank locks the user. Every API call checks
 *       it, so ending a session takes effect at once, not when the access token expires.
 *   <li>Refresh tokens are 256-bit random values stored as SHA-256. Each refresh replaces the
 *       token. Presenting a replaced token again means it was copied: the whole session is
 *       revoked. The exception is a short grace window, so two tabs refreshing at once don't
 *       sign the customer out.
 *   <li>At most {@code max-per-user} live sessions; signing in once more ends the oldest.
 * </ul>
 */
@Service
public class SessionService {

    public static final String REASON_LOGOUT = "LOGOUT";
    public static final String REASON_USER = "USER";
    public static final String REASON_LIMIT = "LIMIT";
    public static final String REASON_REUSE = "REFRESH_REUSE";
    public static final String REASON_PASSWORD = "PASSWORD_CHANGED";
    public static final String REASON_ADMIN = "ADMIN";
    public static final String REASON_LOCKED = "ACCOUNT_LOCKED";

    private static final Duration TOUCH_EVERY = Duration.ofMinutes(1);

    private final SessionRepository sessions;
    private final RefreshTokenRepository refreshTokens;
    private final UserRepository users;
    private final JwtService jwt;
    private final AuditService audit;
    private final SecurityAlerts alerts;
    private final Clock clock;
    private final NexaProperties.Session cfg;
    private final TransactionTemplate tx;

    public SessionService(SessionRepository sessions, RefreshTokenRepository refreshTokens, UserRepository users,
            JwtService jwt, AuditService audit, SecurityAlerts alerts, Clock clock, NexaProperties props,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.refreshTokens = refreshTokens;
        this.users = users;
        this.jwt = jwt;
        this.audit = audit;
        this.alerts = alerts;
        this.clock = clock;
        this.cfg = props.session();
        this.tx = new TransactionTemplate(txManager);
    }

    // ---- per request ----------------------------------------------------------------------------

    /**
     * The caller behind an access token, if its session is live and its user active. Roles come
     * from the database. Marks activity at most once a minute.
     */
    @Transactional
    public Optional<CurrentUser> authenticate(String sessionId, String userId) {
        if (!Ids.looksLike(sessionId, Ids.SESSION) || !Ids.looksLike(userId, Ids.USER)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Optional<UserSession> found = sessions.findByIdAndUserId(sessionId, userId);
        if (found.isEmpty() || !found.get().isLive(now)) {
            return Optional.empty();
        }
        UserSession s = found.get();
        Optional<User> user = users.findById(userId);
        if (user.isEmpty() || !user.get().isActive()) {
            return Optional.empty();
        }
        if (s.getLastSeenAt().plus(TOUCH_EVERY).isBefore(now)) {
            Instant idle = now.plus(cfg.idleTimeout());
            sessions.touch(sessionId, now, idle.isBefore(s.getExpiresAt()) ? idle : s.getExpiresAt());
        }
        return Optional.of(new CurrentUser(userId, sessionId, user.get().getRoles()));
    }

    // ---- sign-in --------------------------------------------------------------------------------

    /** Starts a session for a user who just proved their credentials. Runs in the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public AuthViews.SignIn start(User user, ClientInfo client, Instant now, boolean isNew) {
        List<UserSession> live = sessions.findLive(user.getId(), now);
        int max = Math.max(1, cfg.maxPerUser());
        for (int i = max - 1; i < live.size(); i++) {
            // findLive is newest first, so the tail holds the oldest sessions.
            live.get(i).revoke(REASON_LIMIT, now);
        }
        UserSession session = sessions.save(new UserSession(user.getId(), client, now, cfg.idleTimeout(),
                cfg.absoluteTimeout()));
        String refresh = Ids.secret(32);
        refreshTokens.save(new RefreshToken(session.getId(), CryptoService.sha256Hex(refresh), now,
                session.getExpiresAt()));
        return signIn(user, session, refresh, isNew);
    }

    private AuthViews.SignIn signIn(User user, UserSession session, String refresh, boolean isNew) {
        JwtService.Issued access = jwt.issue(user.getId(), session.getId());
        AuthViews.UserView view = new AuthViews.UserView(user.getId(), user.fullName(), user.getEmail(),
                user.getRoles().stream().map(Enum::name).sorted().toList(), isNew ? Boolean.TRUE : null);
        return new AuthViews.SignIn(new AuthViews.AuthResponse(access.token(), "Bearer", access.expiresInSeconds(), view),
                refresh, session.getExpiresAt());
    }

    // ---- refresh and sign-out -------------------------------------------------------------------

    /**
     * Exchanges a refresh token for a new access token and a new refresh token. Throws 401
     * SESSION_EXPIRED for anything unusable.
     *
     * <p>A replaced token presented again revokes the session (it was copied), except inside the
     * grace window from the same user agent that replaced it: two tabs of one browser refreshing
     * at once. That one gets an access token and keeps the cookie the other tab got. The user
     * agent check keeps the grace from hiding a theft: if a thief refreshes first, the real
     * browser's refresh a moment later doesn't match and ends the session for both.
     */
    public AuthViews.SignIn refresh(String rawToken, ClientInfo client) {
        if (rawToken == null) {
            throw AuthErrors.sessionExpired();
        }
        String hash = CryptoService.sha256Hex(rawToken);
        String uaHash = CryptoService.sha256Hex(client.userAgent() == null ? "" : client.userAgent());
        TxOutcome<AuthViews.SignIn> out = tx.execute(status -> {
            Instant now = clock.instant();
            Optional<RefreshToken> found = refreshTokens.lockByTokenHash(hash);
            if (found.isEmpty()) {
                return TxOutcome.fail(AuthErrors.sessionExpired());
            }
            RefreshToken token = found.get();
            UserSession session = sessions.lockById(token.getSessionId()).orElse(null);
            if (session == null || !session.isLive(now) || !token.getExpiresAt().isAfter(now)) {
                return TxOutcome.fail(AuthErrors.sessionExpired());
            }
            User user = users.findById(session.getUserId()).orElse(null);
            if (user == null || !user.isActive()) {
                return TxOutcome.fail(AuthErrors.sessionExpired());
            }
            if (token.getRotatedAt() != null) {
                boolean inGrace = !token.getRotatedAt().plus(cfg.refreshGrace()).isBefore(now);
                if (inGrace && token.replacedBy(uaHash)) {
                    // Two tabs refreshed at once: give this one an access token, keep the cookie.
                    session.touch(now, cfg.idleTimeout());
                    return TxOutcome.ok(signIn(user, session, null, false));
                }
                session.revoke(REASON_REUSE, now);
                audit.recordAs(AuditActions.REFRESH_REUSE, AuditService.DENIED, user.getId(), user.getId(),
                        session.getId(), inGrace
                                ? "A replaced refresh token was presented again from another browser; session revoked"
                                : "A replaced refresh token was presented again; session revoked");
                alerts.send(user, "Signed out for your safety",
                        "We noticed unusual activity on " + deviceOf(session) + " and signed it out. If this "
                                + "wasn't you, change your password.");
                return TxOutcome.fail(AuthErrors.sessionExpired());
            }
            token.markRotated(now, uaHash);
            String next = Ids.secret(32);
            refreshTokens.save(new RefreshToken(session.getId(), CryptoService.sha256Hex(next), now,
                    session.getExpiresAt()));
            session.touch(now, cfg.idleTimeout());
            return TxOutcome.ok(signIn(user, session, next, false));
        });
        return out.get();
    }

    /** Ends the session the refresh token belongs to, if any. Never fails. */
    public void logout(String rawToken) {
        if (rawToken == null) {
            return;
        }
        String hash = CryptoService.sha256Hex(rawToken);
        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            refreshTokens.lockByTokenHash(hash)
                    .flatMap(t -> sessions.lockById(t.getSessionId()))
                    .filter(s -> s.getRevokedAt() == null)
                    .ifPresent(s -> {
                        s.revoke(REASON_LOGOUT, now);
                        audit.recordAs(AuditActions.LOGOUT, AuditService.SUCCESS, s.getUserId(), s.getUserId(),
                                s.getId(), null);
                    });
        });
    }

    // ---- the customer's devices -----------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<AuthViews.SessionView> list(CurrentUser me) {
        return sessions.findLive(me.userId(), clock.instant()).stream()
                .map(s -> new AuthViews.SessionView(s.getId(), s.getDevice() == null ? "Unknown device" : s.getDevice(),
                        s.getIp(), s.getCreatedAt(), s.getLastSeenAt(), s.getId().equals(me.sessionId())))
                .toList();
    }

    @Transactional
    public void revoke(CurrentUser me, String sessionId) {
        if (!Ids.looksLike(sessionId, Ids.SESSION)) {
            throw ApiException.notFound("Session");
        }
        Instant now = clock.instant();
        UserSession s = sessions.findByIdAndUserId(sessionId, me.userId())
                .filter(x -> x.isLive(now))
                .orElseThrow(() -> ApiException.notFound("Session"));
        s.revoke(REASON_USER, now);
        audit.record(AuditActions.SESSION_REVOKE, AuditService.SUCCESS, me.userId(), "session " + sessionId);
        if (!sessionId.equals(me.sessionId())) {
            users.findById(me.userId()).ifPresent(u -> alerts.send(u, "Device signed out",
                    deviceOf(s) + " was signed out of your account."));
        }
    }

    @Transactional
    public void revokeOthers(CurrentUser me) {
        int n = sessions.revokeAllExcept(me.userId(), me.sessionId(), REASON_USER, clock.instant());
        audit.record(AuditActions.SESSIONS_REVOKE_OTHERS, AuditService.SUCCESS, me.userId(), n + " sessions");
        if (n > 0) {
            users.findById(me.userId()).ifPresent(u -> alerts.send(u, "Other devices signed out",
                    n == 1 ? "1 other device was signed out of your account."
                            : n + " other devices were signed out of your account."));
        }
    }

    /** Ends every session but {@code keepSessionId} (null for all). Runs in the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int revokeAll(String userId, String keepSessionId, String reason) {
        Instant now = clock.instant();
        return keepSessionId == null ? sessions.revokeAll(userId, reason, now)
                : sessions.revokeAllExcept(userId, keepSessionId, reason, now);
    }

    private static String deviceOf(UserSession s) {
        return s.getDevice() == null ? "A device" : s.getDevice();
    }
}
