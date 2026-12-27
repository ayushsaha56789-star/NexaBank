package com.nexabank.seed;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One line of the demo transaction history. {@code type} is "credit" or "debit"; {@code mode},
 * {@code category} and {@code status} use the frontend's values ("UPI", "Auto-debit", "food",
 * "success", ...). {@code accountKey} is a {@link SeedAccount#key()}.
 */
public record SeedTransaction(
        String accountKey,
        Instant date,
        String title,
        String subtitle,
        String category,
        BigDecimal amount,
        String type,
        String mode,
        String status,
        String reference) {
}
