package com.nexabank.auth;

import java.time.Duration;
import java.time.Instant;

import com.nexabank.common.AssignedIdEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.nexabank.common.ClientInfo;
import com.nexabank.common.Ids;

/**
 * One signed-in device. Every access token names its session; the session is checked on every
 * request, so revoking it signs the device out at once.
 *
 * <p>A session ends at the first of: revocation, {@code idleExpiresAt} (no activity for the idle
 * timeout), or {@code expiresAt} (the absolute limit since sign-in).
 */
@Entity
@Table(name = "sessions")
public class UserSession extends AssignedIdEntity {

    @Id
    private String id;

    @Column(name = "user_id", nullable = false, length = 32)
    private String userId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    @Column(name = "idle_expires_at", nullable = false)
    private Instant idleExpiresAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoke_reason", length = 32)
    private String revokeReason;

    @Column(name = "ip", length = 45)
    private String ip;

    @Column(name = "user_agent", length = 255)
    private String userAgent;

    @Column(name = "device", length = 100)
    private String device;

    protected UserSession() {
    }

    public UserSession(String userId, ClientInfo client, Instant now, Duration idle, Duration absolute) {
        this.id = Ids.newId(Ids.SESSION);
        this.userId = userId;
        this.createdAt = now;
        this.lastSeenAt = now;
        this.expiresAt = now.plus(absolute);
        this.idleExpiresAt = min(now.plus(idle), expiresAt);
        this.ip = client.ip();
        this.userAgent = client.userAgent();
        this.device = client.device() == null ? null
                : client.device().length() > 100 ? client.device().substring(0, 100) : client.device();
    }

    public boolean isLive(Instant now) {
        return revokedAt == null && idleExpiresAt.isAfter(now) && expiresAt.isAfter(now);
    }

    public void touch(Instant now, Duration idle) {
        this.lastSeenAt = now;
        this.idleExpiresAt = min(now.plus(idle), expiresAt);
    }

    public void revoke(String reason, Instant now) {
        if (revokedAt == null) {
            this.revokedAt = now;
            this.revokeReason = reason;
        }
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getIdleExpiresAt() {
        return idleExpiresAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public String getRevokeReason() {
        return revokeReason;
    }

    public String getIp() {
        return ip;
    }

    public String getDevice() {
        return device;
    }
}
