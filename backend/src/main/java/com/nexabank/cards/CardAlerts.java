package com.nexabank.cards;

import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import java.math.BigDecimal;
import java.util.Locale;

/**
 * The notifications a card change sends. Titles and bodies are the ones the app used to post
 * itself (src/app/features/cards/cards.ts); in http mode the server sends them instead.
 */
final class CardAlerts {

    private static final String LINK = "/app/cards";

    private CardAlerts() {
    }

    static CustomerAlert frozen(Card card) {
        return security(card, "Card ••" + card.getLast4() + " frozen", "You froze this card from the Cards page.");
    }

    static CustomerAlert internationalOn(Card card) {
        return security(card, "International use turned on", "Card ••" + card.getLast4() + " can now be used abroad.");
    }

    static CustomerAlert blocked(Card card, String reason) {
        String next = "virtual".equals(card.getKind())
                ? "Issue a new virtual card any time."
                : "Replacement card dispatched to your address.";
        return security(card, "Card ••" + card.getLast4() + " blocked",
                "Reported as " + reason.toLowerCase(Locale.ROOT) + ". " + next);
    }

    static CustomerAlert replaced(Card card, String oldLast4) {
        return security(card, "New card ••" + card.getLast4() + " activated", "It replaces card ••" + oldLast4 + ".");
    }

    /** The app writes the credit in whole rupees here; a redemption is always whole rupees. */
    static CustomerAlert redeemed(Card card, BigDecimal value) {
        return new CustomerAlert(card.getUserId(), "credit", "Reward points redeemed",
                Money.format(value) + " statement credit on card ••" + card.getLast4() + ".", LINK);
    }

    private static CustomerAlert security(Card card, String title, String body) {
        return new CustomerAlert(card.getUserId(), "security", title, body, LINK);
    }
}
