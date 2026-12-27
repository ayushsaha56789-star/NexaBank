package com.nexabank.bills;

import com.nexabank.cards.Card;
import com.nexabank.common.Text;
import java.time.Instant;
import java.util.Optional;

/**
 * The biller that shows one of the customer's own credit cards on the Bills page.
 *
 * <p>Such a biller is a "credit-card" biller whose provider is the card's name and whose number is
 * the card's last four digits, as the mock makes it when a card bill is first paid. "Other bank
 * card" with the same four digits is someone else's card and is paid like any other bill.
 */
public final class CardBillers {

    public static final String CATEGORY = "credit-card";
    /** The biller's nickname column. */
    private static final int NICKNAME_MAX = 40;

    private CardBillers() {
    }

    public static boolean isFor(String category, String provider, String consumerNumber, Card card) {
        return CATEGORY.equals(category) && card.isCredit() && card.getName().equals(provider)
                && card.getLast4().equals(consumerNumber);
    }

    /** The card's biller, locked, if the customer has saved or paid one. */
    public static Optional<Biller> lockFor(BillerRepository billers, Card card) {
        return billers.findByUserIdAndCategoryAndConsumerNumber(card.getUserId(), CATEGORY, card.getLast4()).stream()
                .filter(b -> isFor(b.getCategory(), b.getProvider(), b.getConsumerNumber(), card))
                .findFirst()
                .flatMap(b -> billers.lockByIdAndUserId(b.getId(), card.getUserId()));
    }

    /** The nickname the mock gives a card's biller: "{name} ••{last4}". */
    public static String nickname(Card card) {
        return Text.fit(card.getName() + " ••" + card.getLast4(), NICKNAME_MAX);
    }

    /**
     * A new biller for the card, showing what is owed and when it is due (today if the card has
     * no statement yet). Not saved.
     */
    public static Biller newFor(Card card, Instant now) {
        Biller biller = new Biller(card.getUserId(), CATEGORY, card.getName(), card.getLast4(), nickname(card),
                card.getUsed(), card.getDueDate() == null ? now : card.getDueDate(), Biller.DUE, false, now);
        biller.followCard(card.getUsed(), card.getDueDate(), now);
        return biller;
    }
}
