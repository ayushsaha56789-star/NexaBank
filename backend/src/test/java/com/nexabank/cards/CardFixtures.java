package com.nexabank.cards;

import com.nexabank.cards.CardRules.Controls;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Random;

/** Cards with a statement, for tests outside this package. */
public final class CardFixtures {

    private CardFixtures() {
    }

    /** The demo customer's credit card, "NexaOne Metal" ending 4417, owing {@code used}. */
    public static Card creditCard(String userId, BigDecimal used, BigDecimal minDue, Integer points, Instant dueDate,
            Instant now) {
        Card card = new Card(userId, "credit", "NexaOne Metal", "visa", CardNumbers.newPan("visa", "4417", new Random(7)),
                "AARAV SHARMA", "08/30", "obsidian", new BigDecimal("500000"), new BigDecimal("200000"),
                new Controls(true, false, true, false), null, now.minusSeconds(3600));
        card.seedStatement(used, points, dueDate, minDue);
        return card;
    }
}
