package com.nexabank.payees;

import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.nexabank.common.AssignedIdEntity;

/**
 * A saved beneficiary. {@code createdAt} starts the cooling period of a new payee. The account
 * number is stored only encrypted, hashed and masked (see {@link PayeeAccounts}).
 */
@Entity
@Table(name = "payees")
public class Payee extends AssignedIdEntity {

    @Id
    private String id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private String userId;

    @Column(nullable = false, updatable = false)
    private String name;

    private String nickname;

    @Column(nullable = false, updatable = false)
    private String bank;

    @Column(name = "account_enc", nullable = false, updatable = false)
    private String accountEncrypted;

    @Column(name = "account_hash", nullable = false, updatable = false)
    private String accountHash;

    @Column(name = "account_masked", nullable = false, updatable = false)
    private String accountMasked;

    @Column(nullable = false, updatable = false)
    private String ifsc;

    @Column(name = "upi_id", updatable = false)
    private String upiId;

    @Column(nullable = false)
    private boolean favourite;

    @Column(name = "last_paid")
    private Instant lastPaid;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Payee() {
    }

    /** {@code account} must be sealed for this {@code id} and {@code userId}. */
    public Payee(String id, String userId, String name, String nickname, String bank, PayeeAccounts.Sealed account,
            String ifsc, String upiId, boolean favourite, Instant lastPaid, Instant now) {
        this.id = Objects.requireNonNull(id);
        this.userId = Objects.requireNonNull(userId);
        this.name = Objects.requireNonNull(name);
        this.nickname = nickname;
        this.bank = Objects.requireNonNull(bank);
        this.accountEncrypted = account.encrypted();
        this.accountHash = account.hash();
        this.accountMasked = account.masked();
        this.ifsc = Objects.requireNonNull(ifsc);
        this.upiId = upiId;
        this.favourite = favourite;
        this.lastPaid = lastPaid;
        this.createdAt = now;
        this.updatedAt = now;
    }

    void edit(String nickname, boolean favourite, Instant now) {
        this.nickname = nickname;
        this.favourite = favourite;
        this.updatedAt = now;
    }

    public void markPaid(Instant now) {
        this.lastPaid = now;
        this.updatedAt = now;
    }

    @Override
    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public String getName() {
        return name;
    }

    public String getNickname() {
        return nickname;
    }

    public String getBank() {
        return bank;
    }

    /** The ciphertext; {@link PayeeAccounts#reveal} turns it back into the number. */
    public String getAccountEncrypted() {
        return accountEncrypted;
    }

    public String getAccountHash() {
        return accountHash;
    }

    /** The account number with all but the last four digits masked, as the app shows it. */
    public String getAccountMasked() {
        return accountMasked;
    }

    public String getIfsc() {
        return ifsc;
    }

    public String getUpiId() {
        return upiId;
    }

    public boolean isFavourite() {
        return favourite;
    }

    public Instant getLastPaid() {
        return lastPaid;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
