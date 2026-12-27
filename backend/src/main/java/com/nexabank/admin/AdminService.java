package com.nexabank.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.admin.AdminViews.AccountSummary;
import com.nexabank.admin.AdminViews.AuditEntry;
import com.nexabank.admin.AdminViews.AuditPage;
import com.nexabank.admin.AdminViews.RevokeResult;
import com.nexabank.admin.AdminViews.SessionSummary;
import com.nexabank.admin.AdminViews.StatusChange;
import com.nexabank.admin.AdminViews.UserDetail;
import com.nexabank.admin.AdminViews.UserSummary;
import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditEvent;
import com.nexabank.audit.AuditRepository;
import com.nexabank.audit.AuditService;
import com.nexabank.auth.Emails;
import com.nexabank.auth.PasswordService;
import com.nexabank.auth.Phones;
import com.nexabank.auth.Role;
import com.nexabank.auth.SecurityAlerts;
import com.nexabank.auth.SessionRepository;
import com.nexabank.auth.SessionService;
import com.nexabank.auth.User;
import com.nexabank.auth.UserRepository;
import com.nexabank.auth.UserStatus;
import com.nexabank.common.ApiException;
import com.nexabank.common.Ids;
import com.nexabank.common.Masking;
import com.nexabank.common.Text;
import com.nexabank.ledger.AccountRepository;
import com.nexabank.profile.CustomerProfile;
import com.nexabank.profile.CustomerProfileRepository;
import com.nexabank.security.CurrentUser;
import com.nexabank.security.SharedRateLimiter;

/**
 * Staff tools under /api/v1/admin/** (the security chain already requires SUPPORT or ADMIN).
 *
 * <ul>
 *   <li>SUPPORT and ADMIN: search users, view one user (masked), sign a user out everywhere.
 *   <li>ADMIN only: lock and unlock a user, read the audit log.
 *   <li>Staff accounts (SUPPORT or ADMIN) are visible to ADMIN only; to SUPPORT they don't exist.
 *   <li>Nobody acts on their own account here, and no one can lock an administrator.
 *   <li>Lock, unlock and signing a user out need a reason and the staff member's password
 *       again, so a stolen staff session can't use them on its own.
 *   <li>Every call is audited, refusals included. Search terms are not written to the audit log
 *       (they are often an email or phone number).
 * </ul>
 */
@Service
public class AdminService {

    static final int SEARCH_MIN = 3;
    static final int SEARCH_MAX = 100;
    static final int SEARCH_LIMIT_MAX = 50;
    static final int AUDIT_LIMIT_MAX = 100;
    static final int SEARCHES_PER_MINUTE = 30;
    static final int REASON_MAX = 200;
    private static final Pattern ACTION = Pattern.compile("[A-Z_]{1,48}");

    private final UserRepository users;
    private final SessionRepository sessionRepo;
    private final SessionService sessions;
    private final AccountRepository accounts;
    private final CustomerProfileRepository profiles;
    private final AuditRepository auditLog;
    private final AuditService audit;
    private final PasswordService passwords;
    private final SecurityAlerts alerts;
    private final SharedRateLimiter limiter;
    private final TransactionTemplate tx;
    private final Clock clock;

    public AdminService(UserRepository users, SessionRepository sessionRepo, SessionService sessions,
            AccountRepository accounts, CustomerProfileRepository profiles, AuditRepository auditLog,
            AuditService audit, PasswordService passwords, SecurityAlerts alerts, SharedRateLimiter limiter,
            PlatformTransactionManager txManager, Clock clock) {
        this.users = users;
        this.sessionRepo = sessionRepo;
        this.sessions = sessions;
        this.accounts = accounts;
        this.profiles = profiles;
        this.auditLog = auditLog;
        this.audit = audit;
        this.passwords = passwords;
        this.alerts = alerts;
        this.limiter = limiter;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setTimeout(15);
        this.clock = clock;
    }

    // ---- read ------------------------------------------------------------------------------------

    /**
     * Users found by {@code q}, newest first:
     *
     * <ul>
     *   <li>an email address or a mobile number: the user with exactly that one (in any of the
     *       forms registration accepts). A fragment matches nothing, so the search can't list
     *       customers by part of their contact details;
     *   <li>otherwise: users whose full name contains {@code q}, or whose id is {@code q}.
     * </ul>
     */
    public List<UserSummary> search(CurrentUser me, String q, Integer limit) {
        // Before the transaction: the limiter takes a connection of its own.
        limiter.check("admin-search", me.userId(), SEARCHES_PER_MINUTE);
        String term = Text.clean(q);
        if (term == null || term.length() < SEARCH_MIN || term.length() > SEARCH_MAX) {
            throw ApiException.invalidField("q", "Search with " + SEARCH_MIN + " to " + SEARCH_MAX
                    + " characters: a whole email or mobile number, part of a name, or an id.");
        }
        int size = bounded("limit", limit, 20, SEARCH_LIMIT_MAX);
        String email = Emails.normalize(term);
        String phone = email == null ? Phones.normalize(term) : null;
        String kind = email != null ? "email" : phone != null ? "phone" : "name or id";
        String name = email == null && phone == null ? "%" + escapeLike(term.toLowerCase(Locale.ROOT)) + "%" : null;
        String id = email == null && phone == null ? term : null;
        boolean admin = me.has(Role.ADMIN);
        return tx.execute(status -> {
            List<UserSummary> found = users.search(email, phone, id, name, PageRequest.of(0, size)).stream()
                    .filter(u -> admin || !isStaff(u))
                    .map(AdminService::summary)
                    .toList();
            // The kind of search, never the term (often an email or phone number).
            audit.record(AuditActions.ADMIN_USER_VIEW, AuditService.SUCCESS, null,
                    "search by " + kind + ", " + found.size() + " results");
            return found;
        });
    }

    @Transactional(timeout = 15)
    public UserDetail user(CurrentUser me, String userId) {
        User u = visibleUser(me, userId);
        audit.record(AuditActions.ADMIN_USER_VIEW, AuditService.SUCCESS, u.getId(), "detail");
        return detail(me, u);
    }

    /** The audit log, newest first, optionally for one user (as actor or subject) and one action. */
    @Transactional(timeout = 15)
    public AuditPage auditLog(CurrentUser me, String userId, String action, Long before, Integer limit) {
        requireAdmin(me, AuditActions.ADMIN_AUDIT_READ, userId);
        if (userId != null && !Ids.looksLike(userId, Ids.USER)) {
            throw ApiException.invalidField("userId", "Not a user id.");
        }
        if (action != null && !ACTION.matcher(action).matches()) {
            throw ApiException.invalidField("action", "Not an audit action.");
        }
        if (before != null && before <= 0) {
            throw ApiException.invalidField("before", "Must be a positive event id.");
        }
        int size = bounded("limit", limit, 50, AUDIT_LIMIT_MAX);
        List<AuditEntry> events = auditLog.search(userId, action, before, PageRequest.of(0, size)).stream()
                .map(AdminService::entry)
                .toList();
        Long next = events.size() == size ? events.get(events.size() - 1).id() : null;
        audit.record(AuditActions.ADMIN_AUDIT_READ, AuditService.SUCCESS, userId,
                "action=" + (action == null ? "*" : action) + ", before=" + (before == null ? "-" : before) + ", "
                        + events.size() + " events");
        return new AuditPage(events, next);
    }

    // ---- change ----------------------------------------------------------------------------------

    /** Locks a user out (status LOCKED) and ends all their sessions. ADMIN only. */
    public UserDetail lock(CurrentUser me, String userId, StatusChange body) {
        String action = AuditActions.ADMIN_USER_LOCK;
        requireAdmin(me, action, userId);
        User target = visibleUser(me, userId);
        notSelf(me, target, action, "You can't lock your own account.");
        if (target.hasRole(Role.ADMIN)) {
            deny(me, action, target.getId(), "target is an administrator");
            throw ApiException.forbidden("TARGET_IS_ADMIN", "Administrators can't be locked here.");
        }
        String reason = Text.require("reason", body == null ? null : body.reason(), REASON_MAX, "Reason");
        passwords.confirm(me, body.password(), action);
        return tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(target.getId()).orElseThrow(() -> ApiException.notFound("User"));
            if (u.hasRole(Role.ADMIN)) {
                throw ApiException.forbidden("TARGET_IS_ADMIN", "Administrators can't be locked here.");
            }
            if (u.getStatus() == UserStatus.DISABLED) {
                throw ApiException.conflict("USER_DISABLED", "This account is closed.");
            }
            // Flushed before revokeAll's bulk update clears the persistence context.
            u.setStatus(UserStatus.LOCKED, reason, now);
            int ended = sessions.revokeAll(u.getId(), null, SessionService.REASON_LOCKED);
            audit.record(action, AuditService.SUCCESS, u.getId(),
                    "reason=" + reason + "; " + ended + " sessions ended");
            alerts.send(u, "Account locked", "Your account has been locked by the bank and you have been signed "
                    + "out. Contact customer care to unlock it.");
            return detail(me, u);
        });
    }

    /**
     * Sets a LOCKED user back to ACTIVE and clears any sign-in or MPIN lockout. ADMIN only, and
     * never for another administrator.
     */
    public UserDetail unlock(CurrentUser me, String userId, StatusChange body) {
        String action = AuditActions.ADMIN_USER_UNLOCK;
        requireAdmin(me, action, userId);
        User target = visibleUser(me, userId);
        notSelf(me, target, action, "You can't unlock your own account.");
        if (target.hasRole(Role.ADMIN)) {
            // As with lock: an administrator's account is changed by operations, not by a peer,
            // so one admin can't undo another's lockout (or a lock ops put on a compromised one).
            deny(me, action, target.getId(), "target is an administrator");
            throw ApiException.forbidden("TARGET_IS_ADMIN", "Administrators can't be unlocked here.");
        }
        String reason = Text.require("reason", body == null ? null : body.reason(), REASON_MAX, "Reason");
        passwords.confirm(me, body.password(), action);
        return tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(target.getId()).orElseThrow(() -> ApiException.notFound("User"));
            if (u.hasRole(Role.ADMIN)) {
                throw ApiException.forbidden("TARGET_IS_ADMIN", "Administrators can't be unlocked here.");
            }
            if (u.getStatus() == UserStatus.DISABLED) {
                throw ApiException.conflict("USER_DISABLED", "This account is closed.");
            }
            UserStatus was = u.getStatus();
            u.setStatus(UserStatus.ACTIVE, null, now);
            u.clearLockouts(now);
            audit.record(action, AuditService.SUCCESS, u.getId(), "reason=" + reason + "; was " + was);
            return detail(me, u);
        });
    }

    /**
     * Signs a user out on every device. SUPPORT or ADMIN; a staff target needs ADMIN. Like lock
     * and unlock, it needs a reason and the staff member's password.
     */
    public RevokeResult revokeSessions(CurrentUser me, String userId, StatusChange body) {
        String action = AuditActions.ADMIN_SESSIONS_REVOKE;
        User target = visibleUser(me, userId);
        notSelf(me, target, action, "Use Settings › Security to sign out your own devices.");
        String reason = Text.require("reason", body == null ? null : body.reason(), REASON_MAX, "Reason");
        passwords.confirm(me, body.password(), action);
        return tx.execute(status -> {
            User u = users.lockById(target.getId()).orElseThrow(() -> ApiException.notFound("User"));
            int ended = sessions.revokeAll(u.getId(), null, SessionService.REASON_ADMIN);
            audit.record(action, AuditService.SUCCESS, u.getId(),
                    "reason=" + reason + "; " + ended + " sessions ended");
            if (ended > 0) {
                alerts.send(u, "Signed out by the bank",
                        "The bank signed you out on all your devices. Sign in again to continue.");
            }
            return new RevokeResult(ended);
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /**
     * The user, if this staff member may see them: a malformed or unknown id, or a staff account
     * seen by someone who isn't ADMIN, is the same 404.
     */
    private User visibleUser(CurrentUser me, String userId) {
        if (!Ids.looksLike(userId, Ids.USER)) {
            throw ApiException.notFound("User");
        }
        User u = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        if (isStaff(u) && !me.has(Role.ADMIN)) {
            throw ApiException.notFound("User");
        }
        return u;
    }

    private void requireAdmin(CurrentUser me, String action, String subject) {
        if (!me.has(Role.ADMIN)) {
            deny(me, action, Ids.looksLike(subject, Ids.USER) ? subject : null, "requires ADMIN");
            throw ApiException.forbidden("FORBIDDEN", "Only an administrator can do this.");
        }
    }

    private void notSelf(CurrentUser me, User target, String action, String message) {
        if (target.getId().equals(me.userId())) {
            deny(me, action, target.getId(), "own account");
            throw ApiException.rule("OWN_ACCOUNT", message);
        }
    }

    /** A refusal is recorded in its own transaction, so it survives the error that follows. */
    private void deny(CurrentUser me, String action, String subject, String why) {
        audit.recordIndependently(action, AuditService.DENIED, me.userId(), subject, me.sessionId(), why);
    }

    private static boolean isStaff(User u) {
        return u.hasRole(Role.SUPPORT) || u.hasRole(Role.ADMIN);
    }

    private static int bounded(String field, Integer value, int dflt, int max) {
        if (value == null) {
            return dflt;
        }
        if (value < 1 || value > max) {
            throw ApiException.invalidField(field, "Must be between 1 and " + max + ".");
        }
        return value;
    }

    /** LIKE wildcards in the search term match themselves (MySQL's default escape is the backslash). */
    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static List<String> roles(User u) {
        return u.getRoles().stream().map(Enum::name).sorted().toList();
    }

    private static UserSummary summary(User u) {
        return new UserSummary(u.getId(), u.fullName(), Masking.email(u.getEmail()), Masking.phone(u.getPhone()),
                roles(u), u.getStatus().name(), u.getCreatedAt(), u.getLastLoginAt());
    }

    private UserDetail detail(CurrentUser me, User u) {
        Instant now = clock.instant();
        boolean admin = me.has(Role.ADMIN);
        List<SessionSummary> live = sessionRepo.findLive(u.getId(), now).stream()
                .map(s -> new SessionSummary(s.getId(), s.getDevice(), admin ? s.getIp() : null, s.getCreatedAt(),
                        s.getLastSeenAt()))
                .toList();
        List<AccountSummary> accts = accounts.listFor(u.getId()).stream()
                .map(a -> new AccountSummary(a.getId(), a.getType(), a.getName(), Masking.accountNumber(a.getNumber()),
                        a.getStatus(), a.getOpenedOn()))
                .toList();
        CustomerProfile p = profiles.findById(u.getId()).orElse(null);
        Instant loginLock = u.getLockedUntil() != null && u.getLockedUntil().isAfter(now) ? u.getLockedUntil() : null;
        Instant mpinLock = u.getMpinLockedUntil() != null && u.getMpinLockedUntil().isAfter(now)
                ? u.getMpinLockedUntil() : null;
        return new UserDetail(u.getId(), u.fullName(), Masking.email(u.getEmail()), Masking.phone(u.getPhone()),
                roles(u), u.getStatus().name(), u.getStatusReason(), u.getCreatedAt(), u.getLastLoginAt(),
                u.getPasswordChangedAt(), u.getFailedLogins(), loginLock, u.hasMpin(), mpinLock,
                p == null ? null : p.getCustomerId(), p == null ? null : p.getKycStatus(),
                p == null ? null : p.getTier(), live, accts);
    }

    private static AuditEntry entry(AuditEvent e) {
        return new AuditEntry(e.getId(), e.getOccurredAt(), e.getAction(), e.getOutcome(), e.getActorUserId(),
                e.getSubjectUserId(), e.getSessionId(), e.getIp(), e.getRequestId(), e.getDetails());
    }
}
