package com.nexabank.seed;

/** A recent UPI contact. {@code hue} (0-359) colours the contact's avatar in the app. */
public record SeedUpiContact(String name, String upiId, int hue) {
}
