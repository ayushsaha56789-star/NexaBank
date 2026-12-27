package com.nexabank.audit;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/** One audit_log row. Append-only: Hibernate never updates it and the DB user can't either. */
@Entity
@Immutable
@Table(name = "audit_log")
public class AuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "action", nullable = false, length = 48)
    private String action;

    @Column(name = "outcome", nullable = false, length = 8)
    private String outcome;

    @Column(name = "actor_user_id", length = 32)
    private String actorUserId;

    @Column(name = "subject_user_id", length = 32)
    private String subjectUserId;

    @Column(name = "session_id", length = 32)
    private String sessionId;

    @Column(name = "ip", length = 45)
    private String ip;

    @Column(name = "user_agent", length = 255)
    private String userAgent;

    @Column(name = "request_id", length = 36)
    private String requestId;

    @Column(name = "details", length = 1000)
    private String details;

    protected AuditEvent() {
    }

    AuditEvent(Instant occurredAt, String action, String outcome, String actorUserId, String subjectUserId,
            String sessionId, String ip, String userAgent, String requestId, String details) {
        this.occurredAt = occurredAt;
        this.action = action;
        this.outcome = outcome;
        this.actorUserId = actorUserId;
        this.subjectUserId = subjectUserId;
        this.sessionId = sessionId;
        this.ip = ip;
        this.userAgent = userAgent;
        this.requestId = requestId;
        this.details = details;
    }

    public Long getId() {
        return id;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getAction() {
        return action;
    }

    public String getOutcome() {
        return outcome;
    }

    public String getActorUserId() {
        return actorUserId;
    }

    public String getSubjectUserId() {
        return subjectUserId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getIp() {
        return ip;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getDetails() {
        return details;
    }
}
