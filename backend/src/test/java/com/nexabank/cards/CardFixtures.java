package com.nexabank.cards;

import com.nexabank.cards.CardRules.Controls;
import com.nexabank.common.Ids;
import com.nexabank.security.TestCrypto;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Random;

/** Cards for unit tests, with their numbers sealed under the test keys. */
public final class CardFixtures {

    /** Seals and reveals card numbers under {@link TestCrypto#create()}. */
    public static final CardPans PANS = new CardPans(TestCrypto.create());

    private CardFixtures() {
    }

    /** A new card as issuing would make it: a new id, and {@code pan} sealed for it. */
    public static Card card(String userId, String kind, String name, String network, String pan, String holder,
            String expiry, String theme, BigDecimal creditLimit, BigDecimal dailyLimit, Controls controls,
            String linkedAccountId, Instant now) {
        String id = Ids.newId(Ids.CARD);
        return new Card(id, userId, kind, name, network, PANS.seal(id, pan), holder, expiry, theme, creditLimit,
                dailyLimit, controls, linkedAccountId, now);
    }

    /** The card's full number. */
    public static String pan(Card card) {
        return PANS.reveal(card);
    }

    /** The demo customer's credit card, "NexaOne Metal" ending 4417, owing {@code used}. */
    public static Card creditCard(String userId, BigDecimal used, BigDecimal minDue, Integer points, Instant dueDate,
            Instant now) {
        Card card = card(userId, "credit", "NexaOne Metal", "visa", CardNumbers.newPan("visa", "4417", new Random(7)),
                "AARAV SHARMA", "08/30", "obsidian", new BigDecimal("500000"), new BigDecimal("200000"),
                new Controls(true, false, true, false), null, now.minusSeconds(3600));
        card.seedStatement(used, points, dueDate, minDue);
        return card;
    }
}
