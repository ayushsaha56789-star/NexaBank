package com.nexabank.profile;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The profile as the app shows it. Phone and PAN are masked: the app never needs them in full,
 * and a leaked token or injected script should not be able to collect them. Email is in full,
 * as {@code GET /me} already returns it. {@code dob} and {@code pan} are absent until KYC
 * records them.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UserProfileView(String id, String customerId, String firstName, String lastName, String email,
        String phone, LocalDate dob, String pan, String address, String city, String upiId, String kycStatus,
        LocalDate memberSince, String tier) {
}
