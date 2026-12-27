package com.nexabank.auth;

import java.time.Instant;

import com.nexabank.common.AssignedIdEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Proof of a fresh MPIN entry, stored hashed; see {@link StepUpService}. */
@Entity
@Table(name = "step_up_tokens")
public class StepUpToken extends AssignedIdEntity {

    @Id
    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    @Column(name = "user_id", nullable = false, length = 32)
    private String userId;

    @Column(name = "session_id", nullable = false, length = 32)
    private String sessionId;

    @Column(name = "purpose", nullable = false, length = 16)
    private String purpose;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    protected StepUpToken() {
    }

    public StepUpToken(String tokenHash, String userId, String sessionId, String purpose, Instant now,
            Instant expiresAt) {
        this.tokenHash = tokenHash;
        this.userId = userId;
        this.sessionId = sessionId;
        this.purpose = purpose;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    @Override
    public String getId() {
        return tokenHash;
    }

    public Instant getUsedAt() {
        return usedAt;
    }
}
