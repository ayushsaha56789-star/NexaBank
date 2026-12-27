package com.nexabank.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import com.nexabank.common.AssignedIdEntity;

/**
 * A customer's bank account. The balance changes only through {@link LedgerService}, which
 * writes a journal row for every change in the same transaction; the setters for it are
 * package-private for that reason.
 */
@Entity
@Table(name = "accounts")
public class Account extends AssignedIdEntity {

    public static final String SAVINGS = "savings";
    public static final String SALARY = "salary";
    public static final String FIXED_DEPOSIT = "fixed-deposit";
    public static final String CURRENT = "current";

    public static final String ACTIVE = "active";
    public static final String CLOSED = "closed";

    @Id
    private String id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private String userId;

    @Column(nullable = false, updatable = false)
    private String type;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, updatable = false)
    private String number;

    @Column(nullable = false)
    private String ifsc;

    @Column(nullable = false)
    private String branch;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal balance;

    @Column(name = "interest_rate", nullable = false, precision = 5, scale = 2)
    private BigDecimal interestRate;

    @Column(name = "opened_on", nullable = false, updatable = false)
    private LocalDate openedOn;

    @Column(nullable = false)
    private String nominee;

    @Column(name = "term_months")
    private Integer termMonths;

    @Column(name = "maturity_date")
    private LocalDate maturityDate;

    @Column(name = "maturity_amount", precision = 15, scale = 2)
    private BigDecimal maturityAmount;

    @Column(name = "is_primary", nullable = false)
    private boolean primary;

    @Column(nullable = false)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Account() {
    }

    Account(String id, String userId, String type, String name, String number, String ifsc, String branch,
            BigDecimal balance, BigDecimal interestRate, LocalDate openedOn, String nominee, Integer termMonths,
            LocalDate maturityDate, BigDecimal maturityAmount, boolean primary, Instant now) {
        this.id = Objects.requireNonNull(id);
        this.userId = Objects.requireNonNull(userId);
        this.type = Objects.requireNonNull(type);
        this.name = Objects.requireNonNull(name);
        this.number = Objects.requireNonNull(number);
        this.ifsc = Objects.requireNonNull(ifsc);
        this.branch = Objects.requireNonNull(branch);
        this.balance = Objects.requireNonNull(balance);
        this.interestRate = Objects.requireNonNull(interestRate);
        this.openedOn = Objects.requireNonNull(openedOn);
        this.nominee = nominee == null ? "" : nominee;
        this.termMonths = termMonths;
        this.maturityDate = maturityDate;
        this.maturityAmount = maturityAmount;
        this.primary = primary;
        this.status = ACTIVE;
        this.createdAt = now;
        this.updatedAt = now;
    }

    void setBalance(BigDecimal balance, Instant now) {
        this.balance = balance;
        this.updatedAt = now;
    }

    public boolean isActive() {
        return ACTIVE.equals(status);
    }

    public boolean isFixedDeposit() {
        return FIXED_DEPOSIT.equals(type);
    }

    /** Savings, salary and current accounts can pay; a fixed deposit can't. */
    public boolean canPay() {
        return isActive() && !isFixedDeposit();
    }

    /** "XX1234", for alert text and audit details. */
    public String masked() {
        return "XX" + number.substring(Math.max(0, number.length() - 4));
    }

    @Override
    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public String getType() {
        return type;
    }

    public String getName() {
        return name;
    }

    public String getNumber() {
        return number;
    }

    public String getIfsc() {
        return ifsc;
    }

    public String getBranch() {
        return branch;
    }

    public BigDecimal getBalance() {
        return balance;
    }

    public BigDecimal getInterestRate() {
        return interestRate;
    }

    public LocalDate getOpenedOn() {
        return openedOn;
    }

    public String getNominee() {
        return nominee;
    }

    public Integer getTermMonths() {
        return termMonths;
    }

    public LocalDate getMaturityDate() {
        return maturityDate;
    }

    public BigDecimal getMaturityAmount() {
        return maturityAmount;
    }

    public boolean isPrimary() {
        return primary;
    }

    public String getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
