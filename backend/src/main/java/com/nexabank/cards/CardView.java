package com.nexabank.cards;

import com.nexabank.cards.CardRules.Controls;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * A card as the app's {@code BankCard} model has it, with the number and CVV masked: the full
 * details come only from {@code POST /cards/{id}/reveal}. Null fields are left out of the JSON.
 */
public record CardView(
        String id,
        String kind,
        String name,
        String network,
        String last4,
        String holder,
        String expiry,
        String cvv,
        String theme,
        BigDecimal limit,
        BigDecimal used,
        BigDecimal dailyLimit,
        Integer rewardPoints,
        Instant dueDate,
        BigDecimal minDue,
        boolean frozen,
        Controls controls,
        String linkedAccountId,
        String status,
        String blockedReason,
        Instant blockedOn) {

    /** What the card face shows in place of the CVV until the customer reveals it. */
    public static final String MASKED_CVV = "•••";

    public static CardView of(Card c) {
        return new CardView(c.getId(), c.getKind(), c.getName(), c.getNetwork(), c.getLast4(), c.getHolder(),
                c.getExpiry(), MASKED_CVV, c.getTheme(), c.getCreditLimit(), c.getUsed(), c.getDailyLimit(),
                c.getRewardPoints(), c.getDueDate(), c.getMinDue(), c.isFrozen(), c.controls(), c.getLinkedAccountId(),
                c.getStatus(), c.getBlockedReason(), c.getBlockedOn());
    }
}
