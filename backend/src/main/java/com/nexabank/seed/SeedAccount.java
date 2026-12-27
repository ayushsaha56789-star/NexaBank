package com.nexabank.seed;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A bank account in the demo dataset. {@code key} ("acc-sav", "acc-sal", "acc-fd") is local to
 * the dataset; the seeder maps it to the real id. {@code maturityDate} and
 * {@code maturityAmount} are set only for a fixed deposit.
 */
public record SeedAccount(
        String key,
        String type,
        String name,
        String number,
        String ifsc,
        String branch,
        BigDecimal balance,
        BigDecimal interestRate,
        LocalDate openedOn,
        String nominee,
        LocalDate maturityDate,
        BigDecimal maturityAmount,
        boolean primary) {
}
