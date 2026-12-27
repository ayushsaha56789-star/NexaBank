package com.nexabank.ledger;

import com.nexabank.common.Ids;

/**
 * Bank reference numbers, in the shapes the app shows: NEFT "NEXAN" + 11 digits (a 16-character
 * UTR), RTGS "NEXAR" + 16 digits (22 characters), anything else 12 digits (like a UPI RRN).
 * They identify a payment to the customer and to support; they are not secrets and not ids.
 */
public final class References {

    private References() {
    }

    public static String forMode(String mode) {
        return switch (mode) {
            case "NEFT" -> "NEXAN" + Ids.digits(11);
            case "RTGS" -> "NEXAR" + Ids.digits(16);
            default -> Ids.digits(12);
        };
    }
}
