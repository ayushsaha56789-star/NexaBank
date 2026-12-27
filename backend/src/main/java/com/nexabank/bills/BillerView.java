package com.nexabank.bills;

import java.math.BigDecimal;
import java.time.Instant;

/** A biller as the app's {@code Biller} model has it. */
public record BillerView(
        String id,
        String category,
        String provider,
        String consumerNumber,
        String nickname,
        BigDecimal amountDue,
        Instant dueDate,
        String status,
        boolean autopay) {

    public static BillerView of(Biller b) {
        return new BillerView(b.getId(), b.getCategory(), b.getProvider(), b.getConsumerNumber(), b.getNickname(),
                b.getAmountDue(), b.getDueDate(), b.getStatus(), b.isAutopay());
    }
}
