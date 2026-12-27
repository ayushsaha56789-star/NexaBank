package com.nexabank.transfers;

import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.nexabank.common.AssignedIdEntity;

/** Someone the customer paid by UPI id, for the "recent" row on the UPI screen. */
@Entity
@Table(name = "upi_contacts")
public class UpiContact extends AssignedIdEntity {

    @Id
    private String id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private String userId;

    @Column(nullable = false)
    private String name;

    @Column(name = "upi_id", nullable = false, updatable = false)
    private String upiId;

    @Column(nullable = false)
    private int hue;

    @Column(name = "last_paid")
    private Instant lastPaid;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected UpiContact() {
    }

    public UpiContact(String id, String userId, String name, String upiId, int hue, Instant lastPaid, Instant now) {
        this.id = Objects.requireNonNull(id);
        this.userId = Objects.requireNonNull(userId);
        this.name = Objects.requireNonNull(name);
        this.upiId = Objects.requireNonNull(upiId);
        this.hue = Math.floorMod(hue, 360);
        this.lastPaid = lastPaid;
        this.createdAt = now;
    }

    /** The avatar colour the app draws for a UPI id: stable, from the id itself. */
    public static int hueFor(String upiId) {
        return Math.floorMod(upiId.hashCode(), 360);
    }

    void paid(Instant now) {
        this.lastPaid = now;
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

    public String getUpiId() {
        return upiId;
    }

    public int getHue() {
        return hue;
    }

    public Instant getLastPaid() {
        return lastPaid;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
