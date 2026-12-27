package com.nexabank.cards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nexabank.cards.CardRules.Controls;
import com.nexabank.common.Money;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CardRulesTest {

    private static final BigDecimal USED = new BigDecimal("68420.50");

    @Test
    void redeemingTurnsPointsIntoWholeRupeesOffTheBill() {
        CardRules.Redemption r = CardRules.redeem(24580, USED);
        assertEquals(new BigDecimal("6145.00"), r.value());
        assertEquals(new BigDecimal("62275.50"), r.usedAfter());
        assertEquals(24580, r.points());

        // 501 × 0.25 = 125.25, rounded down
        assertEquals(new BigDecimal("125.00"), CardRules.redeem(501, USED).value());
        // Credit beyond the outstanding is not kept.
        assertEquals(new BigDecimal("0.00"), CardRules.redeem(1000, new BigDecimal("100")).usedAfter());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> CardRules.redeem(499, USED));
        assertEquals("You need at least 500 points to redeem.", e.getMessage());
    }

    @Test
    void onlyACreditCardWithEnoughPointsRedeems() {
        assertEquals(Optional.empty(), CardRules.redeemProblem("credit", 500));
        assertEquals(Optional.of("You need at least 500 points to redeem."), CardRules.redeemProblem("credit", 499));
        assertEquals(Optional.of("You need at least 500 points to redeem."), CardRules.redeemProblem("credit", null));
        assertEquals(Optional.of("Only a credit card earns reward points."), CardRules.redeemProblem("debit", null));
    }

    @Test
    void aCardBillCanBePaidUpToWhatIsOwed() {
        assertEquals(Optional.empty(), CardRules.paymentProblem("credit", USED, USED));
        assertEquals(Optional.empty(), CardRules.paymentProblem("credit", new BigDecimal("0.01"), USED));
        assertEquals(Optional.of("You only owe ₹68,420.50."), CardRules.paymentProblem("credit", new BigDecimal("68420.51"), USED));
        assertEquals(Optional.of("Enter an amount greater than zero."), CardRules.paymentProblem("credit", BigDecimal.ZERO, USED));
        assertEquals(Optional.of("Enter an amount greater than zero."), CardRules.paymentProblem("credit", null, USED));
        assertEquals(Optional.of("Amounts can have at most 2 decimal places."),
                CardRules.paymentProblem("credit", new BigDecimal("10.001"), USED));
        assertEquals(Optional.of("Only a credit card has a bill to pay."), CardRules.paymentProblem("debit", BigDecimal.TEN, USED));
    }

    @Test
    void payingLowersTheOutstandingAndTheMinimumDue() {
        CardRules.Payment minimum = CardRules.pay(USED, new BigDecimal("3421"), new BigDecimal("3421"));
        assertEquals(new BigDecimal("64999.50"), minimum.usedAfter());
        assertEquals(new BigDecimal("0.00"), minimum.minDueAfter());

        CardRules.Payment part = CardRules.pay(USED, new BigDecimal("3421"), new BigDecimal("1000"));
        assertEquals(new BigDecimal("2421.00"), part.minDueAfter());

        CardRules.Payment full = CardRules.pay(USED, null, USED);
        assertEquals(new BigDecimal("0.00"), full.usedAfter());
        assertEquals(new BigDecimal("0.00"), full.minDueAfter());
    }

    @Test
    void theDailyLimitRangeDependsOnTheKindOfCard() {
        assertEquals(new BigDecimal("500000.00"), CardRules.maxDailyLimit("credit", new BigDecimal("500000")));
        assertEquals(new BigDecimal("100000.00"), CardRules.maxDailyLimit("credit", new BigDecimal("100000")));
        assertEquals(new BigDecimal("500000.00"), CardRules.maxDailyLimit("credit", new BigDecimal("900000")));
        assertEquals(new BigDecimal("25000.00"), CardRules.maxDailyLimit("virtual", new BigDecimal("25000")));
        assertEquals(new BigDecimal("5000.00"), CardRules.maxDailyLimit("virtual", BigDecimal.ZERO));
        assertEquals(new BigDecimal("200000.00"), CardRules.maxDailyLimit("debit", BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> CardRules.maxDailyLimit("gold", BigDecimal.ZERO));
    }

    @Test
    void aNewDailyLimitIsOnTheSlider() {
        BigDecimal creditLimit = new BigDecimal("500000");
        // The demo cards' limits are all valid.
        assertEquals(Optional.empty(), CardRules.dailyLimitProblem("credit", creditLimit, new BigDecimal("200000")));
        assertEquals(Optional.empty(), CardRules.dailyLimitProblem("debit", BigDecimal.ZERO, new BigDecimal("100000.00")));
        assertEquals(Optional.empty(), CardRules.dailyLimitProblem("virtual", new BigDecimal("25000"), new BigDecimal("25000")));

        assertEquals(Optional.of("The daily limit can't be less than ₹5,000."),
                CardRules.dailyLimitProblem("credit", creditLimit, new BigDecimal("4999")));
        assertEquals(Optional.of("The daily limit can't be less than ₹5,000."),
                CardRules.dailyLimitProblem("credit", creditLimit, null));
        assertEquals(Optional.of("The daily limit for this card can be up to ₹5,00,000."),
                CardRules.dailyLimitProblem("credit", creditLimit, new BigDecimal("505000")));
        assertEquals(Optional.of("The daily limit for this card can be up to ₹2,00,000."),
                CardRules.dailyLimitProblem("debit", BigDecimal.ZERO, new BigDecimal("205000")));
        assertEquals(Optional.of("Choose a daily limit in steps of ₹5,000."),
                CardRules.dailyLimitProblem("credit", creditLimit, new BigDecimal("7500")));
    }

    @Test
    void blockingAndReplacing() {
        assertEquals(Optional.empty(), CardRules.blockProblem("active", "Lost"));
        assertEquals(Optional.empty(), CardRules.blockProblem("active", "Suspicious activity"));
        assertEquals(Optional.of("Choose why you're blocking the card."), CardRules.blockProblem("active", "lost"));
        assertEquals(Optional.of("Choose why you're blocking the card."), CardRules.blockProblem("active", null));
        assertEquals(Optional.of("This card is already blocked."), CardRules.blockProblem("blocked", "Lost"));

        assertEquals(Optional.empty(), CardRules.replaceProblem("blocked"));
        assertEquals(Optional.of("Only a blocked card can be replaced."), CardRules.replaceProblem("active"));

        assertEquals(Optional.empty(), CardRules.updateProblem("active"));
        assertEquals(Optional.of("This card is blocked. Activate the replacement to use a card again."),
                CardRules.updateProblem("blocked"));
    }

    @Test
    void aReplacementStartsWithTheAppsControls() {
        assertEquals(new Controls(true, false, true, true), CardRules.controlsAfterReplace("debit"));
        assertEquals(new Controls(true, false, true, false), CardRules.controlsAfterReplace("credit"));
        assertEquals(new Controls(true, false, false, false), CardRules.controlsAfterReplace("virtual"));
        assertEquals(new Controls(false, false, false, false), Controls.NONE);
    }

    /** Card messages use the shared formatter; these are the strings the app's formatINR gives (Node, en-IN). */
    @Test
    void rupeesAreWrittenAsTheAppWritesThem() {
        assertEquals("₹68,420.50", Money.format(new BigDecimal("68420.5")));
        assertEquals("₹10,00,000", Money.format(new BigDecimal("1000000")));
        assertEquals("₹999", Money.format(new BigDecimal("999")));
        assertEquals("₹1,23,45,678.90", Money.format(new BigDecimal("12345678.9")));
        assertEquals("₹0", Money.format(BigDecimal.ZERO));
        assertEquals("₹1,00,000", Money.format(new BigDecimal("100000.00")));
        assertEquals("₹5,000", Money.format(new BigDecimal("5000")));
        assertEquals("₹0.50", Money.format(new BigDecimal("0.5")));
        assertEquals("₹1,23,45,67,89,012.34", Money.format(new BigDecimal("123456789012.34")));
    }
}
