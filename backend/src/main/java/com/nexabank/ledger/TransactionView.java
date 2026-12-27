package com.nexabank.ledger;

import java.math.BigDecimal;
import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

/** A journal row as the app's {@code Transaction} model has it. Null fields are left out. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TransactionView(
        String id,
        Instant date,
        String title,
        String subtitle,
        String category,
        BigDecimal amount,
        String type,
        String mode,
        String status,
        String accountId,
        String reference,
        BigDecimal balanceAfter,
        String note) {

    public static TransactionView of(LedgerEntry t) {
        return new TransactionView(t.getId(), t.getPostedAt(), t.getTitle(), t.getSubtitle(), t.getCategory(),
                t.getAmount(), t.getDirection(), t.getMode(), t.getStatus(), t.getAccountId(), t.getReference(),
                t.getBalanceAfter(), t.getNote());
    }
}
