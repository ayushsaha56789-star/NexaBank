package com.nexabank.auth;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A refresh token, stored as the SHA-256 of the opaque value in the cookie. */
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id", nullable = false, length = 32)
    private String sessionId;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "rotated_at")
    private Instant rotatedAt;

    /** SHA-256 of the user agent of the refresh that replaced this token. */
    @Column(name = "rotated_ua_hash", length = 64)
    private String rotatedUaHash;

    protected RefreshToken() {
    }

    public RefreshToken(String sessionId, String tokenHash, Instant now, Instant expiresAt) {
        this.sessionId = sessionId;
        this.tokenHash = tokenHash;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public void markRotated(Instant now, String uaHash) {
        this.rotatedAt = now;
        this.rotatedUaHash = uaHash;
    }

    /**
     * True if a refresh with this user agent hash may still use the token after it was
     * replaced (inside the grace window): the same browser, or a token replaced before the hash
     * was recorded.
     */
    public boolean replacedBy(String uaHash) {
        return rotatedUaHash == null || rotatedUaHash.equals(uaHash);
    }

    public String getSessionId() {
        return sessionId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRotatedAt() {
        return rotatedAt;
    }
}
