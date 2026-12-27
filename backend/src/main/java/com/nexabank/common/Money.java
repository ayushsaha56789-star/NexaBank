package com.nexabank.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Money rules: amounts are {@link BigDecimal} rupees with at most two decimals, never floating
 * point. Input with more decimals is rejected, not rounded.
 */
public final class Money {

    public static final BigDecimal ZERO = new BigDecimal("0.00");

    /** Largest value a DECIMAL(15,2) column holds. */
    public static final BigDecimal COLUMN_MAX = new BigDecimal("9999999999999.99");

    private Money() {
    }

    /** Scale 2, exactly. Throws if the value has more than two decimals. */
    public static BigDecimal exact(BigDecimal v) {
        return v.setScale(2, RoundingMode.UNNECESSARY);
    }

    /** Rounds a computed value (interest, a point value) to paise, half-even. */
    public static BigDecimal round(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_EVEN);
    }

    public static BigDecimal of(long rupees) {
        return BigDecimal.valueOf(rupees).setScale(2, RoundingMode.UNNECESSARY);
    }

    /**
     * Validates a client-supplied amount: present, positive, at most two decimals and not larger
     * than {@code max}. Bean validation also checks this on the DTOs; this is the service-side
     * guard every money path calls, so nothing depends on the controller layer alone.
     */
    public static BigDecimal requireAmount(BigDecimal amount, BigDecimal max) {
        if (amount == null) {
            throw ApiException.invalidField("amount", "Enter an amount.");
        }
        if (amount.signum() <= 0) {
            throw ApiException.invalidField("amount", "Enter an amount greater than zero.");
        }
        if (amount.scale() > 2 && amount.stripTrailingZeros().scale() > 2) {
            throw ApiException.invalidField("amount", "Amounts can have at most 2 decimal places.");
        }
        if (amount.compareTo(max) > 0) {
            throw ApiException.invalidField("amount", "That amount is too large.");
        }
        return round(amount);
    }

    /** "₹1,23,456.78" in the Indian grouping (negative: "−₹", as the app shows), for messages and notification text. */
    public static String format(BigDecimal amount) {
        BigDecimal v = round(amount.abs());
        String s = v.toPlainString();
        int dot = s.indexOf('.');
        String whole = s.substring(0, dot);
        String fraction = s.substring(dot);
        StringBuilder grouped = new StringBuilder();
        int n = whole.length();
        if (n <= 3) {
            grouped.append(whole);
        } else {
            String head = whole.substring(0, n - 3);
            String tail = whole.substring(n - 3);
            int start = head.length() % 2;
            if (start > 0) {
                grouped.append(head, 0, start);
            }
            for (int i = start; i < head.length(); i += 2) {
                if (!grouped.isEmpty()) {
                    grouped.append(',');
                }
                grouped.append(head, i, i + 2);
            }
            grouped.append(',').append(tail);
        }
        if (fraction.equals(".00")) {
            fraction = "";
        }
        return (amount.signum() < 0 ? "−₹" : "₹") + grouped + fraction;
    }
}
