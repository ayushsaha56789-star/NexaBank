package com.nexabank.seed;

import java.math.BigDecimal;
import java.time.Instant;

/** A saved biller. {@code status} is "due", "overdue" or "paid". */
public record SeedBiller(
        String category,
        String provider,
        String consumerNumber,
        String nickname,
        BigDecimal amountDue,
        Instant dueDate,
        String status,
        boolean autopay) {
}
