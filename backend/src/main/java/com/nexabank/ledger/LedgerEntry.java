package com.nexabank.ledger;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

import com.nexabank.common.AssignedIdEntity;

/**
 * One journal row: a credit or debit on one account. Append-only: Hibernate never updates it
 * ({@link Immutable}), and the database user has no reason to either. A correction is a new,
 * opposite posting, never an edit.
 */
@Entity
@Immutable
@Table(name = "transactions")
public class LedgerEntry extends AssignedIdEntity {

    @Id
    private String id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "account_id", nullable = false)
    private String accountId;

    @Column(name = "posted_at", nullable = false)
    private Instant postedAt;

    @Column(nullable = false)
    private String direction;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    @Column(name = "balance_after", precision = 15, scale = 2)
    private BigDecimal balanceAfter;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EntryKind kind;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String subtitle;

    @Column(nullable = false)
    private String category;

    @Column(nullable = false)
    private String mode;

    @Column(nullable = false)
    private String status;

    @Column(nullable = false)
    private String reference;

    private String note;

    @Column(name = "related_id")
    private String relatedId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerEntry() {
    }

    LedgerEntry(String id, String userId, String accountId, Instant postedAt, String direction, BigDecimal amount,
            BigDecimal balanceAfter, EntryKind kind, String title, String subtitle, String category, String mode,
            String status, String reference, String note, String relatedId, Instant createdAt) {
        this.id = id;
        this.userId = userId;
        this.accountId = accountId;
        this.postedAt = postedAt;
        this.direction = direction;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.kind = kind;
        this.title = title;
        this.subtitle = subtitle;
        this.category = category;
        this.mode = mode;
        this.status = status;
        this.reference = reference;
        this.note = note;
        this.relatedId = relatedId;
        this.createdAt = createdAt;
    }

    @Override
    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public String getAccountId() {
        return accountId;
    }

    public Instant getPostedAt() {
        return postedAt;
    }

    public String getDirection() {
        return direction;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BigDecimal getBalanceAfter() {
        return balanceAfter;
    }

    public EntryKind getKind() {
        return kind;
    }

    public String getTitle() {
        return title;
    }

    public String getSubtitle() {
        return subtitle;
    }

    public String getCategory() {
        return category;
    }

    public String getMode() {
        return mode;
    }

    public String getStatus() {
        return status;
    }

    public String getReference() {
        return reference;
    }

    public String getNote() {
        return note;
    }

    public String getRelatedId() {
        return relatedId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
