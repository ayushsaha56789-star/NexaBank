package com.nexabank.goals;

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
import java.time.LocalDate;
import java.util.Objects;

/**
 * A savings goal. {@code saved} changes only when money moves into the goal (fund) or back out
 * (delete with a refund); editing the goal never touches it.
 */
@Entity
@Table(name = "savings_goals")
public class SavingsGoal extends AssignedIdEntity {

    @Id
    @Column(name = "id")
    private String id;

    @Column(name = "user_id")
    private String userId;

    @Column(name = "name")
    private String name;

    @Column(name = "icon")
    private String icon;

    @Column(name = "target")
    private BigDecimal target;

    @Column(name = "saved")
    private BigDecimal saved;

    @Column(name = "target_date")
    private LocalDate targetDate;

    @Column(name = "theme")
    private String theme;

    @Column(name = "monthly")
    private BigDecimal monthly;

    @Column(name = "created_on")
    private LocalDate createdOn;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Version
    @Column(name = "version")
    private long version;

    protected SavingsGoal() {
    }

    /** A new goal with nothing saved yet. */
    public SavingsGoal(String userId, String name, String icon, BigDecimal target, LocalDate targetDate, String theme,
            BigDecimal monthly, LocalDate createdOn, Instant now) {
        this.id = Ids.newId(Ids.GOAL);
        this.userId = Objects.requireNonNull(userId, "userId");
        this.saved = Money.ZERO;
        this.createdOn = Objects.requireNonNull(createdOn, "createdOn");
        this.createdAt = Objects.requireNonNull(now, "now");
        apply(name, icon, target, targetDate, theme, monthly);
        this.updatedAt = now;
    }

    /** What the demo customer has already put aside. Seeding only. */
    void seedSaved(BigDecimal saved) {
        this.saved = Money.exact(saved);
    }

    /** Changes the goal itself. What has been saved stays as it is. */
    public void edit(String name, String icon, BigDecimal target, LocalDate targetDate, String theme,
            BigDecimal monthly, Instant now) {
        apply(name, icon, target, targetDate, theme, monthly);
        touch(now);
    }

    /** Money moved into the goal. */
    public void addToSaved(BigDecimal amount, Instant now) {
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        this.saved = Money.exact(saved.add(amount));
        touch(now);
    }

    private void apply(String name, String icon, BigDecimal target, LocalDate targetDate, String theme,
            BigDecimal monthly) {
        this.name = Objects.requireNonNull(name, "name");
        this.icon = Objects.requireNonNull(icon, "icon");
        this.target = Money.exact(target);
        this.targetDate = Objects.requireNonNull(targetDate, "targetDate");
        this.theme = Objects.requireNonNull(theme, "theme");
        this.monthly = Money.exact(monthly);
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

    public String getName() {
        return name;
    }

    public String getIcon() {
        return icon;
    }

    public BigDecimal getTarget() {
        return target;
    }

    public BigDecimal getSaved() {
        return saved;
    }

    public LocalDate getTargetDate() {
        return targetDate;
    }

    public String getTheme() {
        return theme;
    }

    public BigDecimal getMonthly() {
        return monthly;
    }

    public LocalDate getCreatedOn() {
        return createdOn;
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
