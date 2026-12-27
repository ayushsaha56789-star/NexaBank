package com.nexabank.goals;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GoalRulesTest {

    private static BigDecimal r(String v) {
        return new BigDecimal(v);
    }

    /** The savings page's formatINR(v, {decimals: false}), run in Node (en-IN). */
    @Test
    void rupeesAreWholeAsTheSavingsPageWritesThem() {
        assertEquals("₹1,20,001", GoalRules.inr(r("120000.5")));
        assertEquals("₹2,500", GoalRules.inr(r("2500.49")));
        assertEquals("₹2,501", GoalRules.inr(r("2500.5")));
        assertEquals("₹1", GoalRules.inr(r("0.5")));
        assertEquals("₹2,00,000", GoalRules.inr(r("200000")));
        assertEquals("₹0", GoalRules.inr(r("0")));
        assertEquals("₹1,23,45,679", GoalRules.inr(r("12345678.5")));
        assertEquals("₹1,000", GoalRules.inr(r("999.99")));
        assertEquals(Optional.of("You have already saved ₹1,20,001."), GoalRules.targetProblem(r("100000"), r("120000.50")));
    }

    @Test
    void movingMoneyIntoAGoal() {
        BigDecimal saved = r("45000");
        BigDecimal target = r("60000");
        assertEquals(Optional.empty(), GoalRules.fundProblem(r("15000"), saved, target));
        assertEquals(Optional.empty(), GoalRules.fundProblem(r("0.01"), saved, target));
        assertEquals(Optional.of("Enter an amount greater than zero."), GoalRules.fundProblem(null, saved, target));
        assertEquals(Optional.of("Enter an amount greater than zero."), GoalRules.fundProblem(r("0"), saved, target));
        assertEquals(Optional.of("Amounts can have at most 2 decimal places."), GoalRules.fundProblem(r("10.005"), saved, target));
        assertEquals(Optional.of("Only ₹15,000 left to reach this goal."), GoalRules.fundProblem(r("15000.01"), saved, target));
        // The per-move cap is checked before what is left.
        assertEquals(Optional.of("You can move up to ₹2,00,000 at a time."),
                GoalRules.fundProblem(r("200000.01"), BigDecimal.ZERO, r("5000000")));
        assertEquals(Optional.empty(), GoalRules.fundProblem(r("200000"), BigDecimal.ZERO, r("5000000")));
        // A reached goal takes nothing more.
        assertEquals(Optional.of("Only ₹0 left to reach this goal."), GoalRules.fundProblem(r("1"), target, target));
        assertEquals(r("0.00"), GoalRules.remaining(r("70000"), target));
    }

    @Test
    void closingAGoalThatHoldsMoneyNeedsAnAccount() {
        assertEquals(Optional.empty(), GoalRules.deleteProblem(BigDecimal.ZERO, null));
        assertEquals(Optional.empty(), GoalRules.deleteProblem(r("1500"), "acc_x"));
        assertEquals(Optional.of("Choose an account to move ₹1,500 back to."), GoalRules.deleteProblem(r("1500"), " "));
        assertEquals("From goal “Goa trip”", GoalRules.refundSubtitle("Goa trip"));
    }
}
