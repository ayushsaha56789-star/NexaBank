package com.nexabank.seed;

import java.time.LocalDate;

/**
 * The customer's profile in the demo dataset.
 *
 * <p>{@code email} and {@code phone} are the demo customer's; for a newly registered user the
 * seeder uses the email and phone from the registration instead. {@code upiHandle} is the full
 * UPI id, e.g. {@code aarav@nexa}.
 */
public record SeedProfile(
        String firstName,
        String lastName,
        String email,
        String phone,
        LocalDate dob,
        String pan,
        String address,
        String city,
        String upiHandle,
        String kycStatus,
        String tier,
        LocalDate memberSince) {
}
