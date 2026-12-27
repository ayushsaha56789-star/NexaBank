package com.nexabank.cards;

import com.nexabank.cards.CardRules.Controls;
import com.nexabank.seed.DemoSeedContributor;
import com.nexabank.seed.SeedCard;
import com.nexabank.seed.SeedContext;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.random.RandomGenerator;
import org.springframework.stereotype.Component;

/**
 * Issues the demo customer's three cards. The dataset fixes everything the app shows (last four
 * digits, expiry, limits, what is owed); the rest of each number is random, so no two demo
 * customers share a card number, and the CVV follows from it.
 */
@Component
public class CardSeedContributor implements DemoSeedContributor {

    private final CardRepository cards;
    private final RandomGenerator random = new SecureRandom();

    public CardSeedContributor(CardRepository cards) {
        this.cards = cards;
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public void seed(SeedContext ctx) {
        List<SeedCard> seeds = ctx.dataset().cards();
        Instant now = ctx.clock().instant();
        for (int i = 0; i < seeds.size(); i++) {
            SeedCard s = seeds.get(i);
            // One millisecond apart, so listing by issue time keeps the dataset's order.
            Instant issued = now.minusMillis(seeds.size() - i);
            Card card = new Card(ctx.userId(), s.kind(), s.name(), s.network(),
                    CardNumbers.newPan(s.network(), s.last4(), random), s.holder(), s.expiry(), s.theme(), s.limit(),
                    s.dailyLimit(), new Controls(s.online(), s.international(), s.contactless(), s.atm()),
                    ctx.accountIdOrNull(s.linkedAccountKey()), issued);
            card.seedStatement(s.used(), s.rewardPoints(), s.dueDate(), s.minDue());
            if (s.frozen()) {
                card.setFrozen(true, issued);
            }
            cards.save(card);
        }
    }
}
