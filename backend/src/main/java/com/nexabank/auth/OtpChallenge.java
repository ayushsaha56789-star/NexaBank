package com.nexabank.auth;

import java.time.Duration;
import java.time.Instant;

import com.nexabank.common.AssignedIdEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.nexabank.common.Ids;

/**
 * A one-time passcode that was sent, for sign-in (LOGIN, tied to a user) or registration
 * (REGISTER, carrying the applicant's details until the account exists).
 *
 * <p>Only an HMAC of the code is stored. Wrong attempts are counted across resends, so asking
 * for a new code doesn't reset the guess budget.
 */
@Entity
@Table(name = "otp_challenges")
public class OtpChallenge extends AssignedIdEntity {

    public static final String LOGIN = "LOGIN";
    public static final String REGISTER = "REGISTER";

    @Id
    private String id;

    @Column(name = "purpose", nullable = false, length = 16)
    private String purpose;

    @Column(name = "user_id", length = 32)
    private String userId;

    @Column(name = "email", length = 254)
    private String email;

    @Column(name = "phone", length = 20)
    private String phone;

    @Column(name = "first_name", length = 60)
    private String firstName;

    @Column(name = "last_name", length = 60)
    private String lastName;

    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "send_count", nullable = false)
    private int sendCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "last_sent_at", nullable = false)
    private Instant lastSentAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "ip", length = 45)
    private String ip;

    protected OtpChallenge() {
    }

    private OtpChallenge(String purpose, Instant now, Duration ttl, String ip) {
        this.id = Ids.newId(Ids.CHALLENGE);
        this.purpose = purpose;
        this.sendCount = 1;
        this.createdAt = now;
        this.lastSentAt = now;
        this.expiresAt = now.plus(ttl);
        this.ip = ip;
    }

    public static OtpChallenge forLogin(User user, Instant now, Duration ttl, String ip) {
        OtpChallenge c = new OtpChallenge(LOGIN, now, ttl, ip);
        c.userId = user.getId();
        c.email = user.getEmail();
        return c;
    }

    public static OtpChallenge forRegistration(String email, String phone, String firstName, String lastName,
            Instant now, Duration ttl, String ip) {
        OtpChallenge c = new OtpChallenge(REGISTER, now, ttl, ip);
        c.email = email;
        c.phone = phone;
        c.firstName = firstName;
        c.lastName = lastName;
        return c;
    }

    /** Usable for a code check: not consumed, not expired, guesses left. */
    public boolean isOpen(Instant now, int maxAttempts) {
        return consumedAt == null && expiresAt.isAfter(now) && attempts < maxAttempts;
    }

    /** The code hash is set separately because it is an HMAC over the challenge id. */
    public void setCode(String codeHash) {
        this.codeHash = codeHash;
    }

    public void resend(String codeHash, Instant now, Duration ttl) {
        this.codeHash = codeHash;
        this.sendCount++;
        this.lastSentAt = now;
        this.expiresAt = now.plus(ttl);
    }

    public void recordWrongAttempt() {
        attempts++;
    }

    public int attemptsLeft(int maxAttempts) {
        return Math.max(0, maxAttempts - attempts);
    }

    public void markVerified(Instant now) {
        this.verifiedAt = now;
    }

    public void consume(Instant now) {
        this.consumedAt = now;
    }

    public String getId() {
        return id;
    }

    public String getPurpose() {
        return purpose;
    }

    public String getUserId() {
        return userId;
    }

    public String getEmail() {
        return email;
    }

    public String getPhone() {
        return phone;
    }

    public String getFirstName() {
        return firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public int getSendCount() {
        return sendCount;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastSentAt() {
        return lastSentAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public Instant getConsumedAt() {
        return consumedAt;
    }
}
