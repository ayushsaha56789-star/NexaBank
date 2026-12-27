package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.ClientInfo;
import com.nexabank.common.Ids;
import com.nexabank.common.Masking;
import com.nexabank.common.TxOutcome;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.PasswordHasher;
import com.nexabank.security.PasswordPolicy;
import com.nexabank.security.SharedRateLimiter;

/**
 * Sign-in (password, then a one-time code) and registration (verify the email, then set a
 * password).
 *
 * <p>What it guards against:
 * <ul>
 *   <li><b>Guessing:</b> password and code failures count together; the fifth locks sign-in for
 *       15 minutes. Each code allows 5 tries in all, across resends. Per-email and per-IP rate
 *       limits apply on top.
 *   <li><b>Account discovery:</b> an unknown email gets the same answer, the same lockout and
 *       the same hashing time as a wrong password. Registration always sends a code; only the
 *       mailbox owner, who has the code, learns that the email is taken.
 *   <li><b>Races:</b> counters are changed with the user row locked (then the challenge row,
 *       always in that order), so parallel guesses can't exceed the limit.
 *   <li><b>Rollback of counters:</b> a failure is returned out of the transaction and thrown
 *       after the commit, so the incremented counter is saved.
 * </ul>
 * Argon2 runs outside the row lock for sign-in, so a slow hash never holds a lock.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    /** Codes sent to one email (all challenges) within {@link #SEND_WINDOW}. */
    static final int MAX_SENDS_PER_EMAIL = 10;
    static final Duration SEND_WINDOW = Duration.ofMinutes(15);

    private final UserRepository users;
    private final OtpChallengeRepository challenges;
    private final SessionService sessions;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final OtpCodes codes;
    private final OtpSender sender;
    private final LoginLockout unknownLockout;
    private final SharedRateLimiter limiter;
    private final AuditService audit;
    private final SecurityAlerts alerts;
    private final CustomerProvisioner provisioner;
    private final Clock clock;
    private final NexaProperties props;
    private final TransactionTemplate tx;

    public AuthService(UserRepository users, OtpChallengeRepository challenges, SessionService sessions,
            PasswordHasher hasher, PasswordPolicy policy, OtpCodes codes, OtpSender sender, LoginLockout unknownLockout,
            SharedRateLimiter limiter, AuditService audit, SecurityAlerts alerts, CustomerProvisioner provisioner,
            Clock clock, NexaProperties props, PlatformTransactionManager txManager) {
        this.users = users;
        this.challenges = challenges;
        this.sessions = sessions;
        this.hasher = hasher;
        this.policy = policy;
        this.codes = codes;
        this.sender = sender;
        this.unknownLockout = unknownLockout;
        this.limiter = limiter;
        this.audit = audit;
        this.alerts = alerts;
        this.provisioner = provisioner;
        this.clock = clock;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * A code to send once the challenge is committed. {@code staff}: the code is for a SUPPORT or
     * ADMIN sign-in, so it is never put in the response, not even in development or the sandbox.
     */
    private record Pending(OtpChallenge challenge, String code, String firstName, boolean staff) {
    }

    // ---- sign-in --------------------------------------------------------------------------------

    public AuthViews.ChallengeView login(String rawEmail, String password, ClientInfo client) {
        if (rawEmail == null || rawEmail.isBlank()) {
            throw ApiException.invalidField("email", "Enter your email address.");
        }
        if (password == null || password.isEmpty()) {
            throw ApiException.invalidField("password", "Enter your password.");
        }
        String email = Emails.require("email", rawEmail);
        if (password.length() > 1024) {
            throw AuthErrors.badCredentials();
        }
        limiter.check("login-email", email, props.rateLimit().loginPerEmail());

        Optional<User> found = users.findByEmail(email);
        if (found.isEmpty()) {
            return unknownEmail(email, password);
        }
        User user = found.get();
        Instant start = clock.instant();
        if (user.isLoginLocked(start)) {
            hasher.dummyMatch(password);
            audit.recordAs(AuditActions.LOGIN_LOCKED, AuditService.DENIED, null, user.getId(), null,
                    "sign-in attempted while locked");
            throw AuthErrors.accountLocked(user.loginLockSecondsLeft(start));
        }
        boolean correct = hasher.matches(password, user.getPasswordHash());
        String upgraded = correct && hasher.needsRehash(user.getPasswordHash()) ? hasher.hash(password) : null;

        Pending pending = tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(user.getId()).orElseThrow();
            if (u.isLoginLocked(now)) {
                return TxOutcome.<Pending>fail(AuthErrors.accountLocked(u.loginLockSecondsLeft(now)));
            }
            if (!correct) {
                return TxOutcome.<Pending>fail(loginFailure(u, now, AuditActions.LOGIN_PASSWORD, "wrong password",
                        AuthErrors.badCredentials()));
            }
            if (!u.isActive()) {
                audit.recordAs(AuditActions.LOGIN_PASSWORD, AuditService.DENIED, null, u.getId(), null,
                        "account " + u.getStatus());
                return TxOutcome.<Pending>fail(AuthErrors.accountDisabled());
            }
            ApiException tooMany = sendLimit(email, now);
            if (tooMany != null) {
                return TxOutcome.<Pending>fail(tooMany);
            }
            if (upgraded != null) {
                u.upgradePasswordHash(upgraded, now);
            }
            OtpChallenge c = OtpChallenge.forLogin(u, now, props.otp().ttl(), client.ip());
            String code = codes.generate(email);
            c.setCode(codes.hash(c.getId(), code));
            challenges.save(c);
            audit.recordAs(AuditActions.LOGIN_PASSWORD, AuditService.SUCCESS, u.getId(), u.getId(), null,
                    "code sent to " + Masking.email(email));
            return TxOutcome.ok(new Pending(c, code, u.getFirstName(), isStaff(u)));
        }).get();
        return deliver(pending);
    }

    /** No such account: behave exactly like a wrong password, lockout included. */
    private AuthViews.ChallengeView unknownEmail(String email, String password) {
        long locked = unknownLockout.lockedFor(email);
        hasher.dummyMatch(password);
        if (locked > 0) {
            throw AuthErrors.accountLocked(locked);
        }
        boolean nowLocked = unknownLockout.recordFailure(email);
        audit.recordIndependently(AuditActions.LOGIN_PASSWORD, AuditService.FAILURE, null, null, null,
                "unknown email " + Masking.email(email));
        throw nowLocked ? AuthErrors.accountLocked(props.login().lockout().toSeconds()) : AuthErrors.badCredentials();
    }

    /** Counts a failed password or code on a locked user row; returns the error to throw after commit. */
    private ApiException loginFailure(User u, Instant now, String action, String what, ApiException normal) {
        boolean locked = u.recordLoginFailure(props.login().maxFailures(), props.login().lockout(), now);
        audit.recordAs(action, AuditService.FAILURE, null, u.getId(), null, what);
        if (locked) {
            audit.recordAs(AuditActions.LOGIN_LOCKED, AuditService.DENIED, null, u.getId(), null,
                    "sign-in locked for " + props.login().lockout().toMinutes() + " minutes");
            alerts.send(u, "Sign-in locked", "Sign-in was locked for " + AuthErrors.minutes(
                    props.login().lockout().toSeconds()) + " after too many failed attempts. If this wasn't you, "
                    + "change your password.");
            return AuthErrors.accountLocked(props.login().lockout().toSeconds());
        }
        return normal;
    }

    public AuthViews.SignIn verifyLoginOtp(String challengeId, String otp, ClientInfo client) {
        String code = requireCode(otp);
        OtpChallenge plain = findChallenge(challengeId, OtpChallenge.LOGIN);
        limiter.check("login-email", plain.getEmail(), props.rateLimit().loginPerEmail());

        return tx.execute(status -> {
            Instant now = clock.instant();
            User u = users.lockById(plain.getUserId()).orElse(null);
            OtpChallenge c = challenges.lockById(plain.getId()).orElse(null);
            int max = props.otp().maxAttempts();
            if (u == null || c == null || !c.isOpen(now, max)) {
                return TxOutcome.<AuthViews.SignIn>fail(AuthErrors.otpExpired());
            }
            if (u.isLoginLocked(now)) {
                c.consume(now);
                return TxOutcome.<AuthViews.SignIn>fail(AuthErrors.accountLocked(u.loginLockSecondsLeft(now)));
            }
            if (!u.isActive()) {
                c.consume(now);
                return TxOutcome.<AuthViews.SignIn>fail(AuthErrors.accountDisabled());
            }
            if (!codes.matches(c.getId(), code, c.getCodeHash())) {
                c.recordWrongAttempt();
                ApiException e = loginFailure(u, now, AuditActions.LOGIN_OTP, "wrong code",
                        AuthErrors.otpInvalid(Math.min(c.attemptsLeft(max), u.loginAttemptsLeft(props.login().maxFailures()))));
                if (e.status().value() == 423 || c.attemptsLeft(max) == 0) {
                    c.consume(now);
                }
                return TxOutcome.<AuthViews.SignIn>fail(e);
            }
            c.consume(now);
            u.recordLoginSuccess(now);
            AuthViews.SignIn signIn = sessions.start(u, client, now, false);
            audit.recordAs(AuditActions.LOGIN_OTP, AuditService.SUCCESS, u.getId(), u.getId(), null,
                    "signed in on " + (client.device() == null ? "unknown device" : client.device()));
            alerts.send(u, "New sign-in", "Your account was signed in on "
                    + (client.device() == null ? "a new device" : client.device())
                    + ". If this wasn't you, sign out all devices and change your password.");
            return TxOutcome.ok(signIn);
        }).get();
    }

    // ---- codes ----------------------------------------------------------------------------------

    public AuthViews.ChallengeView resend(String challengeId) {
        OtpChallenge plain = findChallenge(challengeId, null);
        Pending pending = tx.execute(status -> {
            Instant now = clock.instant();
            User u = null;
            if (OtpChallenge.LOGIN.equals(plain.getPurpose())) {
                u = users.lockById(plain.getUserId()).orElse(null);
                if (u == null) {
                    return TxOutcome.<Pending>fail(AuthErrors.otpExpired());
                }
            }
            OtpChallenge c = challenges.lockById(plain.getId()).orElse(null);
            if (c == null || !c.isOpen(now, props.otp().maxAttempts()) || c.getVerifiedAt() != null) {
                return TxOutcome.<Pending>fail(AuthErrors.otpExpired());
            }
            if (u != null && u.isLoginLocked(now)) {
                return TxOutcome.<Pending>fail(AuthErrors.accountLocked(u.loginLockSecondsLeft(now)));
            }
            if (u != null && !u.isActive()) {
                return TxOutcome.<Pending>fail(AuthErrors.accountDisabled());
            }
            Instant next = c.getLastSentAt().plus(props.otp().resendAfter());
            if (next.isAfter(now)) {
                return TxOutcome.<Pending>fail(AuthErrors.resendTooSoon(Duration.between(now, next).toSeconds() + 1));
            }
            if (c.getSendCount() >= props.otp().maxSends()) {
                return TxOutcome.<Pending>fail(AuthErrors.sendLimit());
            }
            ApiException tooMany = sendLimit(c.getEmail(), now);
            if (tooMany != null) {
                return TxOutcome.<Pending>fail(tooMany);
            }
            String code = codes.generate(c.getEmail());
            c.resend(codes.hash(c.getId(), code), now, props.otp().ttl());
            audit.recordAs(AuditActions.OTP_RESEND, AuditService.SUCCESS, null, c.getUserId(), null,
                    c.getPurpose() + " code resent to " + Masking.email(c.getEmail()));
            return TxOutcome.ok(new Pending(c, code, u != null ? u.getFirstName() : c.getFirstName(), u != null && isStaff(u)));
        }).get();
        return deliver(pending);
    }

    private ApiException sendLimit(String email, Instant now) {
        return challenges.countSendsSince(email, now.minus(SEND_WINDOW)) >= MAX_SENDS_PER_EMAIL
                ? AuthErrors.sendLimit() : null;
    }

    private AuthViews.ChallengeView deliver(Pending p) {
        OtpChallenge c = p.challenge();
        sender.send(new OtpMessage(c.getEmail(), p.firstName(), p.code(), c.getPurpose(), props.otp().ttl()));
        Instant now = clock.instant();
        long resendIn = Math.max(0, Duration.between(now, c.getLastSentAt().plus(props.otp().resendAfter())).toSeconds());
        return new AuthViews.ChallengeView(c.getId(), Masking.email(c.getEmail()),
                Math.max(0, Duration.between(now, c.getExpiresAt()).toSeconds()), resendIn,
                codes.revealInResponse() && !p.staff() ? p.code() : null);
    }

    private static boolean isStaff(User u) {
        return u.hasRole(Role.SUPPORT) || u.hasRole(Role.ADMIN);
    }

    // ---- registration ---------------------------------------------------------------------------

    /** Step 1: send a code to the email. Always answers with a challenge, taken or not. */
    public AuthViews.ChallengeView registerStart(String firstName, String lastName, String rawEmail, String rawPhone,
            ClientInfo client) {
        String first = Names.require("firstName", firstName, "first name");
        String last = Names.optional("lastName", lastName, "last name");
        String email = Emails.require("email", rawEmail);
        String phone = Phones.require("phone", rawPhone);
        limiter.check("register-email", email, props.rateLimit().loginPerEmail());

        Pending pending = tx.execute(status -> {
            Instant now = clock.instant();
            ApiException tooMany = sendLimit(email, now);
            if (tooMany != null) {
                return TxOutcome.<Pending>fail(tooMany);
            }
            OtpChallenge c = OtpChallenge.forRegistration(email, phone, first, last, now, props.otp().ttl(), client.ip());
            String code = codes.generate(email);
            c.setCode(codes.hash(c.getId(), code));
            challenges.save(c);
            audit.recordAs(AuditActions.REGISTER_OTP, AuditService.SUCCESS, null, null, null,
                    "code sent to " + Masking.email(email));
            return TxOutcome.ok(new Pending(c, code, first, false));
        }).get();
        return deliver(pending);
    }

    /** Step 2: check the code. 409 EMAIL_TAKEN only now, to someone who proved they own the mailbox. */
    public void registerVerify(String challengeId, String otp) {
        String code = requireCode(otp);
        OtpChallenge plain = findChallenge(challengeId, OtpChallenge.REGISTER);
        limiter.check("register-email", plain.getEmail(), props.rateLimit().loginPerEmail());
        tx.execute(status -> {
            Instant now = clock.instant();
            OtpChallenge c = challenges.lockById(plain.getId()).orElse(null);
            int max = props.otp().maxAttempts();
            if (c == null || !c.isOpen(now, max)) {
                return TxOutcome.<Void>fail(AuthErrors.otpExpired());
            }
            if (!codes.matches(c.getId(), code, c.getCodeHash())) {
                c.recordWrongAttempt();
                audit.recordAs(AuditActions.REGISTER_VERIFY, AuditService.FAILURE, null, null, null,
                        "wrong code for " + Masking.email(c.getEmail()));
                if (c.attemptsLeft(max) == 0) {
                    c.consume(now);
                }
                return TxOutcome.<Void>fail(AuthErrors.otpInvalid(c.attemptsLeft(max)));
            }
            if (users.existsByEmail(c.getEmail())) {
                c.consume(now);
                audit.recordAs(AuditActions.REGISTER_VERIFY, AuditService.DENIED, null, null, null,
                        "email already registered: " + Masking.email(c.getEmail()));
                return TxOutcome.<Void>fail(AuthErrors.emailTaken());
            }
            if (c.getVerifiedAt() == null) {
                c.markVerified(now);
            }
            audit.recordAs(AuditActions.REGISTER_VERIFY, AuditService.SUCCESS, null, null, null,
                    "email verified: " + Masking.email(c.getEmail()));
            return TxOutcome.<Void>ok(null);
        }).get();
    }

    /** Step 3: set the password; creates the customer and signs them in. */
    public AuthViews.SignIn registerComplete(String challengeId, String password, ClientInfo client) {
        OtpChallenge plain = findChallenge(challengeId, OtpChallenge.REGISTER);
        Instant start = clock.instant();
        if (!registrationOpen(plain, start)) {
            throw AuthErrors.registrationExpired();
        }
        policy.check("password", password, plain.getEmail(), plain.getFirstName(), plain.getLastName());
        if (users.existsByEmail(plain.getEmail())) {
            throw AuthErrors.emailTaken();
        }
        String hash = hasher.hash(password);
        try {
            return tx.execute(status -> {
                Instant now = clock.instant();
                OtpChallenge c = challenges.lockById(plain.getId()).orElse(null);
                if (c == null || !registrationOpen(c, now)) {
                    return TxOutcome.<AuthViews.SignIn>fail(AuthErrors.registrationExpired());
                }
                if (users.existsByEmail(c.getEmail())) {
                    c.consume(now);
                    return TxOutcome.<AuthViews.SignIn>fail(AuthErrors.emailTaken());
                }
                c.consume(now);
                User u = users.saveAndFlush(new User(c.getEmail(), c.getPhone(), c.getFirstName(), c.getLastName(),
                        hash, EnumSet.of(Role.CUSTOMER), now));
                provisioner.provision(u, now);
                u.recordLoginSuccess(now);
                AuthViews.SignIn signIn = sessions.start(u, client, now, true);
                audit.recordAs(AuditActions.REGISTER, AuditService.SUCCESS, u.getId(), u.getId(), null,
                        "customer registered");
                return TxOutcome.ok(signIn);
            }).get();
        } catch (DataIntegrityViolationException e) {
            // Lost a race with another registration for the same email.
            log.info("Registration race for {}", Masking.email(plain.getEmail()));
            throw AuthErrors.emailTaken();
        }
    }

    private boolean registrationOpen(OtpChallenge c, Instant now) {
        return c.getVerifiedAt() != null && c.getConsumedAt() == null
                && c.getVerifiedAt().plus(props.otp().registerWindow()).isAfter(now);
    }

    // ---- helpers --------------------------------------------------------------------------------

    private static String requireCode(String otp) {
        String code = otp == null ? "" : otp.strip();
        if (!code.matches("[0-9]{6}")) {
            throw ApiException.invalidField("otp", "Enter the 6-digit code.");
        }
        return code;
    }

    /** The challenge, read without a lock, or 400 OTP_EXPIRED (unknown ids look like expired ones). */
    private OtpChallenge findChallenge(String challengeId, String purpose) {
        if (!Ids.looksLike(challengeId, Ids.CHALLENGE)) {
            throw AuthErrors.otpExpired();
        }
        return challenges.findById(challengeId)
                .filter(c -> purpose == null || purpose.equals(c.getPurpose()))
                .orElseThrow(AuthErrors::otpExpired);
    }
}
