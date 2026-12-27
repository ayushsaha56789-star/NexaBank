package com.nexabank.profile;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.nexabank.common.AssignedIdEntity;

/**
 * KYC and contact details beyond the sign-in identity. The PAN is stored encrypted
 * ({@code pan_enc}, AES-GCM with the field key ring), bound to the customer ({@link #panContext}),
 * and only ever shown masked.
 */
@Entity
@Table(name = "customer_profiles")
public class CustomerProfile extends AssignedIdEntity {

    public static final String KYC_VERIFIED = "verified";
    public static final String KYC_PENDING = "pending";
    public static final String TIER_CLASSIC = "Classic";

    @Id
    @Column(name = "user_id")
    private String userId;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private String customerId;

    private LocalDate dob;

    @Column(name = "pan_enc")
    private String panEncrypted;

    @Column(nullable = false)
    private String address;

    @Column(nullable = false)
    private String city;

    @Column(name = "upi_handle", nullable = false, updatable = false)
    private String upiHandle;

    @Column(name = "kyc_status", nullable = false)
    private String kycStatus;

    @Column(nullable = false)
    private String tier;

    @Column(name = "member_since", nullable = false, updatable = false)
    private LocalDate memberSince;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CustomerProfile() {
    }

    CustomerProfile(String userId, String customerId, LocalDate dob, String panEncrypted, String address,
            String city, String upiHandle, String kycStatus, String tier, LocalDate memberSince, Instant now) {
        this.userId = Objects.requireNonNull(userId);
        this.customerId = Objects.requireNonNull(customerId);
        this.dob = dob;
        this.panEncrypted = panEncrypted;
        this.address = address == null ? "" : address;
        this.city = city == null ? "" : city;
        this.upiHandle = Objects.requireNonNull(upiHandle);
        this.kycStatus = Objects.requireNonNull(kycStatus);
        this.tier = Objects.requireNonNull(tier);
        this.memberSince = Objects.requireNonNull(memberSince);
        this.updatedAt = now;
    }

    void changeAddress(String address, String city, Instant now) {
        this.address = address;
        this.city = city;
        this.updatedAt = now;
    }

    @Override
    public String getId() {
        return userId;
    }

    public String getUserId() {
        return userId;
    }

    public String getCustomerId() {
        return customerId;
    }

    public LocalDate getDob() {
        return dob;
    }

    String getPanEncrypted() {
        return panEncrypted;
    }

    /** The associated data that binds a PAN to its customer's profile. */
    public static String panContext(String userId) {
        return "customer_profiles.pan_enc:" + Objects.requireNonNull(userId, "userId");
    }

    public String getAddress() {
        return address;
    }

    public String getCity() {
        return city;
    }

    public String getUpiHandle() {
        return upiHandle;
    }

    public String getKycStatus() {
        return kycStatus;
    }

    public String getTier() {
        return tier;
    }

    public LocalDate getMemberSince() {
        return memberSince;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
