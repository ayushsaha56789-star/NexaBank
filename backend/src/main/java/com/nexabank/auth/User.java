package com.nexabank.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

import com.nexabank.common.AssignedIdEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import com.nexabank.common.Ids;

/**
 * A person who can sign in: a customer or a member of staff.
 *
 * <p>Credentials are only stored hashed (Argon2id). Counters and locks change only while the
 * row is locked ({@link UserRepository#lockById}), so parallel guesses can't race past a limit.
 */
@Entity
@Table(name = "users")
public class User extends AssignedIdEntity {

    @Id
    private String id;

    @Column(name = "email", nullable = false, length = 254)
    private String email;

    @Column(name = "phone", nullable = false, length = 20)
    private String phone;

    @Column(name = "first_name", nullable = false, length = 60)
    private String firstName;

    @Column(name = "last_name", nullable = false, length = 60)
    private String lastName;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private UserStatus status;

    @Column(name = "status_reason", length = 200)
    private String statusReason;

    @Column(name = "failed_logins", nullable = false)
    private int failedLogins;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "mpin_hash")
    private String mpinHash;

    @Column(name = "mpin_failed", nullable = false)
    private int mpinFailed;

    @Column(name = "mpin_locked_until")
    private Instant mpinLockedUntil;

    @Column(name = "mpin_reset_at")
    private Instant mpinResetAt;

    @Column(name = "password_changed_at", nullable = false)
    private Instant passwordChangedAt;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 16)
    private Set<Role> roles = new HashSet<>();

    protected User() {
    }

    public User(String email, String phone, String firstName, String lastName, String passwordHash,
            Set<Role> roles, Instant now) {
        this.id = Ids.newId(Ids.USER);
        this.email = email;
        this.phone = phone;
        this.firstName = firstName;
        this.lastName = lastName;
        this.passwordHash = passwordHash;
        this.status = UserStatus.ACTIVE;
        this.roles = new HashSet<>(roles);
        this.passwordChangedAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }

    // ---- sign-in lockout ------------------------------------------------------------------------

    public boolean isLoginLocked(Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    public long loginLockSecondsLeft(Instant now) {
        return lockedUntil == null ? 0 : Math.max(1, Duration.between(now, lockedUntil).toSeconds());
    }

    /**
     * Counts a failed password or OTP. Returns true if this failure locked the account (the
     * counter then restarts, so the next window allows the full number of tries again).
     */
    public boolean recordLoginFailure(int maxFailures, Duration lockout, Instant now) {
        if (lockedUntil != null && !lockedUntil.isAfter(now)) {
            lockedUntil = null;
        }
        failedLogins++;
        updatedAt = now;
        if (failedLogins >= maxFailures) {
            failedLogins = 0;
            lockedUntil = now.plus(lockout);
            return true;
        }
        return false;
    }

    public int loginAttemptsLeft(int maxFailures) {
        return Math.max(0, maxFailures - failedLogins);
    }

    public void recordLoginSuccess(Instant now) {
        failedLogins = 0;
        lockedUntil = null;
        lastLoginAt = now;
        updatedAt = now;
    }

    // ---- MPIN -----------------------------------------------------------------------------------

    public boolean hasMpin() {
        return mpinHash != null;
    }

    public boolean isMpinLocked(Instant now) {
        return mpinLockedUntil != null && mpinLockedUntil.isAfter(now);
    }

    public long mpinLockSecondsLeft(Instant now) {
        return mpinLockedUntil == null ? 0 : Math.max(1, Duration.between(now, mpinLockedUntil).toSeconds());
    }

    /** Counts a wrong MPIN; returns true if this one locked the MPIN. */
    public boolean recordMpinFailure(int maxFailures, Duration lockout, Instant now) {
        if (mpinLockedUntil != null && !mpinLockedUntil.isAfter(now)) {
            mpinLockedUntil = null;
        }
        mpinFailed++;
        updatedAt = now;
        if (mpinFailed >= maxFailures) {
            mpinFailed = 0;
            mpinLockedUntil = now.plus(lockout);
            return true;
        }
        return false;
    }

    public int mpinAttemptsLeft(int maxFailures) {
        return Math.max(0, maxFailures - mpinFailed);
    }

    public void recordMpinSuccess(Instant now) {
        if (mpinFailed != 0 || mpinLockedUntil != null) {
            mpinFailed = 0;
            mpinLockedUntil = null;
            updatedAt = now;
        }
    }

    /** Sets or resets the MPIN (already hashed), clearing any MPIN lock. */
    public void setMpinHash(String hash, Instant now) {
        this.mpinHash = hash;
        this.mpinFailed = 0;
        this.mpinLockedUntil = null;
        this.updatedAt = now;
    }

    /** Marks a reset with the password: payments out are held to a small total for a while. */
    public void recordMpinReset(Instant now) {
        this.mpinResetAt = now;
        this.updatedAt = now;
    }

    /** When the MPIN was last reset with the password; null if never. */
    public Instant getMpinResetAt() {
        return mpinResetAt;
    }

    // ---- password, status -----------------------------------------------------------------------

    public void changePasswordHash(String hash, Instant now) {
        this.passwordHash = hash;
        this.passwordChangedAt = now;
        this.updatedAt = now;
    }

    /** Replaces the hash with a stronger one of the same password (parameters were raised). */
    public void upgradePasswordHash(String hash, Instant now) {
        this.passwordHash = hash;
        this.updatedAt = now;
    }

    public void setStatus(UserStatus status, String reason, Instant now) {
        this.status = status;
        this.statusReason = reason;
        this.updatedAt = now;
    }

    /** An admin unlock also clears the temporary sign-in and MPIN lockouts. */
    public void clearLockouts(Instant now) {
        this.failedLogins = 0;
        this.lockedUntil = null;
        this.mpinFailed = 0;
        this.mpinLockedUntil = null;
        this.updatedAt = now;
    }

    public void addRole(Role role, Instant now) {
        if (roles.add(role)) {
            updatedAt = now;
        }
    }

    // ---- getters --------------------------------------------------------------------------------

    public String getId() {
        return id;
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

    public String fullName() {
        return (firstName + " " + lastName).trim();
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public UserStatus getStatus() {
        return status;
    }

    public boolean isActive() {
        return status == UserStatus.ACTIVE;
    }

    public String getStatusReason() {
        return statusReason;
    }

    public int getFailedLogins() {
        return failedLogins;
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    public String getMpinHash() {
        return mpinHash;
    }

    public Instant getMpinLockedUntil() {
        return mpinLockedUntil;
    }

    public Instant getPasswordChangedAt() {
        return passwordChangedAt;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Set<Role> getRoles() {
        return roles.isEmpty() ? EnumSet.noneOf(Role.class) : EnumSet.copyOf(roles);
    }

    public boolean hasRole(Role role) {
        return roles.contains(role);
    }
}
