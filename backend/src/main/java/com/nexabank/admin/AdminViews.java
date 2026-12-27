package com.nexabank.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * What staff see of a customer. Email and phone are masked, account numbers show their last four
 * digits and balances are never shown: support needs to recognise a caller and their accounts,
 * not to read their money.
 */
public final class AdminViews {

    private AdminViews() {
    }

    /** One row of a user search. */
    public record UserSummary(String id, String name, String email, String phone, List<String> roles,
            String status, Instant createdAt, Instant lastLoginAt) {
    }

    /**
     * One user. {@code loginLockedUntil} and {@code mpinLockedUntil} are set only while the
     * temporary lockout is still running. Session IPs are shown to ADMIN only.
     */
    public record UserDetail(String id, String name, String email, String phone, List<String> roles, String status,
            String statusReason, Instant createdAt, Instant lastLoginAt, Instant passwordChangedAt, int failedLogins,
            Instant loginLockedUntil, boolean mpinSet, Instant mpinLockedUntil, String customerId, String kycStatus,
            String tier, List<SessionSummary> sessions, List<AccountSummary> accounts) {
    }

    public record SessionSummary(String id, String device, String ip, Instant createdAt, Instant lastSeenAt) {
    }

    /** {@code number} is masked to its last four digits. */
    public record AccountSummary(String id, String type, String name, String number, String status,
            LocalDate openedOn) {
    }

    public record RevokeResult(int revoked) {
    }

    public record AuditEntry(long id, Instant occurredAt, String action, String outcome, String actorUserId,
            String subjectUserId, String sessionId, String ip, String requestId, String details) {
    }

    /** {@code nextBefore}: pass as {@code before} for the next (older) page; null on the last page. */
    public record AuditPage(List<AuditEntry> events, Long nextBefore) {
    }

    /** POST /admin/users/{id}/lock and /unlock. {@code password} is the staff member's own. */
    public record StatusChange(String reason, String password) {
    }
}
