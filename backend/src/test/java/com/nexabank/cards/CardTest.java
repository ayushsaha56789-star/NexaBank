package com.nexabank.cards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nexabank.cards.CardRules.Controls;
import com.nexabank.common.Ids;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class CardTest {

    private static final Instant ISSUED = Instant.parse("2026-01-10T04:30:00Z");
    private static final Instant LATER = Instant.parse("2026-12-27T06:30:00Z");
    private final SplittableRandom random = new SplittableRandom(5);

    private Card credit() {
        Card c = CardFixtures.card("usr_aaaaaaaaaaaaaaaaaaaa", "credit", "NexaOne Metal", "visa",
                CardNumbers.newPan("visa", "4417", random), "AARAV SHARMA", "08/30", "obsidian",
                new BigDecimal("500000"), new BigDecimal("200000"), new Controls(true, false, true, true), null, ISSUED);
        c.seedStatement(new BigDecimal("68420.50"), 24580, ISSUED, new BigDecimal("3421"));
        return c;
    }

    private static CardPans.Sealed seal(Card c, String pan) {
        return CardFixtures.PANS.seal(c.getId(), pan);
    }

    @Test
    void aNewCardIsActiveAndTakesItsLastFourFromTheNumber() {
        Card c = credit();
        assertTrue(Ids.looksLike(c.getId(), Ids.CARD));
        assertEquals("4417", c.getLast4());
        assertEquals(Card.ACTIVE, c.getStatus());
        assertFalse(c.isFrozen());
        assertEquals(new BigDecimal("500000.00"), c.getCreditLimit());
        assertEquals(new BigDecimal("68420.50"), c.getUsed());
        assertEquals(ISSUED, c.getCreatedAt());
    }

    @Test
    void blockingTurnsEverythingOffAndLocksTheCard() {
        Card c = credit();
        c.block("Lost", LATER);
        assertTrue(c.isBlocked());
        assertTrue(c.isFrozen());
        assertEquals(Controls.NONE, c.controls());
        assertEquals("Lost", c.getBlockedReason());
        assertEquals(LATER, c.getBlockedOn());
        assertEquals(LATER, c.getUpdatedAt());

        assertThrows(IllegalStateException.class, () -> c.setFrozen(false, LATER));
        assertThrows(IllegalStateException.class, () -> c.setControls(new Controls(true, true, true, true), LATER));
        assertThrows(IllegalStateException.class, () -> c.setDailyLimit(new BigDecimal("5000"), LATER));
        assertThrows(IllegalStateException.class, () -> c.block("Stolen", LATER));
    }

    @Test
    void aReplacementGetsANewNumberAndStartsAfresh() {
        Card c = credit();
        assertThrows(IllegalStateException.class, () -> c.replace(seal(c, CardNumbers.newPan("visa", "1111", random)), "12/31", LATER));
        c.block("Stolen", LATER);
        String oldPan = CardFixtures.pan(c);
        assertThrows(IllegalArgumentException.class, () -> c.replace(seal(c, CardNumbers.newPan("visa", "4417", random)), "12/31", LATER));

        String pan = CardNumbers.newPan("visa", CardNumbers.newLast4(random, "4417"), random);
        c.replace(seal(c, pan), "12/31", LATER);
        assertFalse(c.isBlocked());
        assertFalse(c.isFrozen());
        assertNull(c.getBlockedReason());
        assertNull(c.getBlockedOn());
        assertEquals(pan, CardFixtures.pan(c));
        assertFalse(oldPan.equals(CardFixtures.pan(c)));
        assertEquals(CardNumbers.last4(pan), c.getLast4());
        assertEquals("12/31", c.getExpiry());
        assertEquals(CardRules.controlsAfterReplace("credit"), c.controls());
        // What is owed and the points carry over to the new card.
        assertEquals(new BigDecimal("68420.50"), c.getUsed());
        assertEquals(24580, c.getRewardPoints());
    }

    @Test
    void paymentsAndRedemptionsChangeWhatIsOwed() {
        Card c = credit();
        c.applyPayment(CardRules.pay(c.getUsed(), c.getMinDue(), new BigDecimal("1000")), LATER);
        assertEquals(new BigDecimal("67420.50"), c.getUsed());
        assertEquals(new BigDecimal("2421.00"), c.getMinDue());

        c.applyRedemption(CardRules.redeem(c.getRewardPoints(), c.getUsed()), LATER);
        assertEquals(0, c.getRewardPoints());
        assertEquals(new BigDecimal("61275.50"), c.getUsed());

        Card debit = CardFixtures.card("usr_aaaaaaaaaaaaaaaaaaaa", "debit", "Debit", "rupay", CardNumbers.newPan("rupay", "8023", random),
                "AARAV SHARMA", "11/29", "aurora", BigDecimal.ZERO, new BigDecimal("100000"), Controls.NONE, null, ISSUED);
        debit.applyPayment(new CardRules.Payment(BigDecimal.ZERO, BigDecimal.ZERO), LATER);
        assertNull(debit.getMinDue(), "a card without a minimum due keeps none");
    }

    @Test
    void theViewNeverCarriesTheNumberOrCvv() {
        Card c = credit();
        CardView v = CardView.of(c);
        assertEquals("•••", v.cvv());
        assertEquals("4417", v.last4());
        assertEquals(c.getCreditLimit(), v.limit());
        assertEquals(c.controls(), v.controls());
        assertFalse(v.toString().contains(CardFixtures.pan(c)));
        assertTrue(Arrays.stream(CardView.class.getRecordComponents()).noneMatch(rc -> rc.getName().equals("number")));

        CardSecretsView secrets = new CardSecretsView(CardFixtures.pan(c), "849", "08/30");
        assertFalse(secrets.toString().contains(CardFixtures.pan(c)));
        assertFalse(secrets.toString().contains("849"));
    }
}
