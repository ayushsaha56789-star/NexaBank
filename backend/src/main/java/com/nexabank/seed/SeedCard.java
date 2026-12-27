package com.nexabank.seed;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A card in the demo dataset. There is no CVV: the server derives it. {@code holder} is the
 * customer's full name in capitals. {@code rewardPoints}, {@code dueDate} and {@code minDue}
 * are set only for the credit card; {@code linkedAccountKey} only for cards drawn on an account.
 */
public record SeedCard(
        String key,
        String kind,
        String name,
        String network,
        String last4,
        String holder,
        String expiry,
        String theme,
        BigDecimal limit,
        BigDecimal used,
        BigDecimal dailyLimit,
        Integer rewardPoints,
        Instant dueDate,
        BigDecimal minDue,
        boolean frozen,
        boolean online,
        boolean international,
        boolean contactless,
        boolean atm,
        String linkedAccountKey) {
}
