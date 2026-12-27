package com.nexabank.bills;

import com.nexabank.common.AssignedIdEntity;
import com.nexabank.common.Ids;
import com.nexabank.common.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** A saved biller and its current bill. Category and status hold the app's values ("electricity", "due"). */
@Entity
@Table(name = "billers")
public class Biller extends AssignedIdEntity {

    public static final String DUE = "due";
    public static final String OVERDUE = "overdue";
    public static final String PAID = "paid";

    @Id
    @Column(name = "id")
    private String id;

    @Column(name = "user_id")
    private String userId;

    @Column(name = "category")
    private String category;

    @Column(name = "provider")
    private String provider;

    @Column(name = "consumer_number")
    private String consumerNumber;

    @Column(name = "nickname")
    private String nickname;

    @Column(name = "amount_due")
    private BigDecimal amountDue;

    @Column(name = "due_date")
    private Instant dueDate;

    @Column(name = "status")
    private String status;

    @Column(name = "autopay")
    private boolean autopay;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Version
    @Column(name = "version")
    private long version;

    protected Biller() {
    }

    public Biller(String userId, String category, String provider, String consumerNumber, String nickname,
            BigDecimal amountDue, Instant dueDate, String status, boolean autopay, Instant now) {
        this.id = Ids.newId(Ids.BILLER);
        this.userId = Objects.requireNonNull(userId, "userId");
        this.category = Objects.requireNonNull(category, "category");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.consumerNumber = Objects.requireNonNull(consumerNumber, "consumerNumber");
        this.nickname = Objects.requireNonNull(nickname, "nickname");
        this.amountDue = Money.exact(amountDue);
        this.dueDate = Objects.requireNonNull(dueDate, "dueDate");
        this.status = Objects.requireNonNull(status, "status");
        this.autopay = autopay;
        this.createdAt = Objects.requireNonNull(now, "now");
        this.updatedAt = now;
    }

    /** The two things the customer can change on a saved biller. */
    public void edit(String nickname, boolean autopay, Instant now) {
        this.nickname = Objects.requireNonNull(nickname, "nickname");
        this.autopay = autopay;
        touch(now);
    }

    /** The bill is settled: nothing is due until the next one. */
    public void markPaid(Instant now) {
        this.amountDue = Money.ZERO;
        this.status = PAID;
        touch(now);
    }

    /** A biller for one of the customer's own cards follows the card: what is owed and when. */
    public void followCard(BigDecimal owed, Instant cardDueDate, Instant now) {
        this.amountDue = Money.exact(owed);
        this.status = owed.signum() > 0 ? DUE : PAID;
        if (cardDueDate != null) {
            this.dueDate = cardDueDate;
        }
        touch(now);
    }

    private void touch(Instant now) {
        this.updatedAt = Objects.requireNonNull(now, "now");
    }

    @Override
    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public String getCategory() {
        return category;
    }

    public String getProvider() {
        return provider;
    }

    public String getConsumerNumber() {
        return consumerNumber;
    }

    public String getNickname() {
        return nickname;
    }

    public BigDecimal getAmountDue() {
        return amountDue;
    }

    public Instant getDueDate() {
        return dueDate;
    }

    public String getStatus() {
        return status;
    }

    public boolean isAutopay() {
        return autopay;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
