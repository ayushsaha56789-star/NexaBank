package com.nexabank.seed;

import java.time.Instant;

/** A saved payee. {@code nickname}, {@code upiId} and {@code lastPaid} may be null. */
public record SeedPayee(
        String key,
        String name,
        String nickname,
        String bank,
        String accountNumber,
        String ifsc,
        String upiId,
        boolean favourite,
        Instant lastPaid) {
}
