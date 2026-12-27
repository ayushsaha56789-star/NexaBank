package com.nexabank.cards;

import com.nexabank.cards.CardRules.Controls;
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

/**
 * A customer's card. The full number is held only encrypted and bound to this card (see
 * {@link CardPans}); it never leaves the server except through the reveal endpoint. The CVV is
 * not stored at all but derived from the number and expiry. Kind, network, theme and status hold
 * the app's own values ("credit", "visa", ...).
 */
@Entity
@Table(name = "cards")
public class Card extends AssignedIdEntity {

    public static final String ACTIVE = "active";
    public static final String BLOCKED = "blocked";

    @Id
    @Column(name = "id")
    private String id;

    @Column(name = "user_id")
    private String userId;

    @Column(name = "kind")
    private String kind;

    @Column(name = "name")
    private String name;

    @Column(name = "network")
    private String network;

    @Column(name = "pan_enc", nullable = false)
    private String panEncrypted;

    @Column(name = "last4")
    private String last4;

    @Column(name = "holder")
    private String holder;

    @Column(name = "expiry")
    private String expiry;

    @Column(name = "theme")
    private String theme;

    @Column(name = "credit_limit")
    private BigDecimal creditLimit;

    @Column(name = "used")
    private BigDecimal used;

    @Column(name = "daily_limit")
    private BigDecimal dailyLimit;

    @Column(name = "reward_points")
    private Integer rewardPoints;

    @Column(name = "due_date")
    private Instant dueDate;

    @Column(name = "min_due")
    private BigDecimal minDue;

    @Column(name = "frozen")
    private boolean frozen;

    @Column(name = "ctl_online")
    private boolean ctlOnline;

    @Column(name = "ctl_international")
    private boolean ctlInternational;

    @Column(name = "ctl_contactless")
    private boolean ctlContactless;

    @Column(name = "ctl_atm")
    private boolean ctlAtm;

    @Column(name = "linked_account_id")
    private String linkedAccountId;

    @Column(name = "status")
    private String status;

    @Column(name = "blocked_reason")
    private String blockedReason;

    @Column(name = "blocked_on")
    private Instant blockedOn;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Version
    @Column(name = "version")
    private long version;

    protected Card() {
    }

    /**
     * A new, active card with nothing spent on it. {@code number} is the card number sealed for
     * {@code id} ({@link CardPans#seal}), and gives the last four digits.
     */
    public Card(String id, String userId, String kind, String name, String network, CardPans.Sealed number,
            String holder, String expiry, String theme, BigDecimal creditLimit, BigDecimal dailyLimit,
            Controls controls, String linkedAccountId, Instant now) {
        if (!Ids.looksLike(id, Ids.CARD)) {
            throw new IllegalArgumentException("Not a card id");
        }
        this.id = id;
        this.userId = Objects.requireNonNull(userId, "userId");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.name = Objects.requireNonNull(name, "name");
        this.network = Objects.requireNonNull(network, "network");
        this.panEncrypted = number.encrypted();
        this.last4 = number.last4();
        this.holder = Objects.requireNonNull(holder, "holder");
        this.expiry = Objects.requireNonNull(expiry, "expiry");
        this.theme = Objects.requireNonNull(theme, "theme");
        this.creditLimit = Money.exact(creditLimit);
        this.used = Money.ZERO;
        this.dailyLimit = Money.exact(dailyLimit);
        this.linkedAccountId = linkedAccountId;
        this.status = ACTIVE;
        setControls(controls);
        this.createdAt = Objects.requireNonNull(now, "now");
        this.updatedAt = now;
    }

    /** The demo statement: what is owed, the points earned and the next bill. Seeding only. */
    void seedStatement(BigDecimal used, Integer rewardPoints, Instant dueDate, BigDecimal minDue) {
        this.used = Money.exact(used);
        this.rewardPoints = rewardPoints;
        this.dueDate = dueDate;
        this.minDue = minDue == null ? null : Money.exact(minDue);
    }

    // ---- changes from the card page --------------------------------------------------------------

    public void setFrozen(boolean frozen, Instant now) {
        requireActive();
        this.frozen = frozen;
        touch(now);
    }

    public void setControls(Controls controls, Instant now) {
        requireActive();
        setControls(controls);
        touch(now);
    }

    public void setDailyLimit(BigDecimal dailyLimit, Instant now) {
        requireActive();
        this.dailyLimit = Money.exact(dailyLimit);
        touch(now);
    }

    /** Blocks the card for good: it is frozen, every control is off, and only a replacement brings it back. */
    public void block(String reason, Instant now) {
        requireActive();
        this.status = BLOCKED;
        this.blockedReason = Objects.requireNonNull(reason, "reason");
        this.blockedOn = now;
        this.frozen = true;
        setControls(Controls.NONE);
        touch(now);
    }

    /**
     * Activates a replacement in place of a blocked card: a new number, sealed for this card's
     * id, and expiry (so a new CVV), unfrozen, with the app's starting controls. What is owed and
     * the points carry over.
     */
    public void replace(CardPans.Sealed newNumber, String newExpiry, Instant now) {
        if (!isBlocked()) {
            throw new IllegalStateException("Only a blocked card can be replaced.");
        }
        if (newNumber.last4().equals(last4)) {
            throw new IllegalArgumentException("A replacement needs new last four digits.");
        }
        this.panEncrypted = newNumber.encrypted();
        this.last4 = newNumber.last4();
        this.expiry = Objects.requireNonNull(newExpiry, "newExpiry");
        this.status = ACTIVE;
        this.blockedReason = null;
        this.blockedOn = null;
        this.frozen = false;
        setControls(CardRules.controlsAfterReplace(kind));
        touch(now);
    }

    /** Records a card bill payment worked out by {@link CardRules#pay}. */
    public void applyPayment(CardRules.Payment payment, Instant now) {
        this.used = Money.exact(payment.usedAfter());
        if (this.minDue != null) {
            this.minDue = Money.exact(payment.minDueAfter());
        }
        touch(now);
    }

    /** Records a redemption worked out by {@link CardRules#redeem}: every point is spent. */
    public void applyRedemption(CardRules.Redemption redemption, Instant now) {
        this.rewardPoints = 0;
        this.used = Money.exact(redemption.usedAfter());
        touch(now);
    }

    private void setControls(Controls controls) {
        Objects.requireNonNull(controls, "controls");
        this.ctlOnline = controls.online();
        this.ctlInternational = controls.international();
        this.ctlContactless = controls.contactless();
        this.ctlAtm = controls.atm();
    }

    private void requireActive() {
        if (isBlocked()) {
            throw new IllegalStateException("This card is blocked.");
        }
    }

    private void touch(Instant now) {
        this.updatedAt = Objects.requireNonNull(now, "now");
    }

    // ---- reading ---------------------------------------------------------------------------------

    public boolean isBlocked() {
        return BLOCKED.equals(status);
    }

    public boolean isCredit() {
        return "credit".equals(kind);
    }

    public Controls controls() {
        return new Controls(ctlOnline, ctlInternational, ctlContactless, ctlAtm);
    }

    @Override
    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public String getKind() {
        return kind;
    }

    public String getName() {
        return name;
    }

    public String getNetwork() {
        return network;
    }

    /** The sealed card number; {@link CardPans#reveal} decrypts it. */
    String getPanEncrypted() {
        return panEncrypted;
    }

    public String getLast4() {
        return last4;
    }

    public String getHolder() {
        return holder;
    }

    public String getExpiry() {
        return expiry;
    }

    public String getTheme() {
        return theme;
    }

    public BigDecimal getCreditLimit() {
        return creditLimit;
    }

    public BigDecimal getUsed() {
        return used;
    }

    public BigDecimal getDailyLimit() {
        return dailyLimit;
    }

    public Integer getRewardPoints() {
        return rewardPoints;
    }

    public Instant getDueDate() {
        return dueDate;
    }

    public BigDecimal getMinDue() {
        return minDue;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public String getLinkedAccountId() {
        return linkedAccountId;
    }

    public String getStatus() {
        return status;
    }

    public String getBlockedReason() {
        return blockedReason;
    }

    public Instant getBlockedOn() {
        return blockedOn;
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
