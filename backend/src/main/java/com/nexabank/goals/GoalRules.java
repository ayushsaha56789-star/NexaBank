package com.nexabank.goals;

import com.nexabank.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The savings-goal form's rules, from src/app/features/savings/savings.ts. Messages are the
 * app's, ending in a full stop as the server's do.
 */
public final class GoalRules {

    public static final int MAX_NAME = 32;
    public static final BigDecimal MIN_TARGET = new BigDecimal("1000.00");
    /** ₹5 crore. */
    public static final BigDecimal MAX_TARGET = new BigDecimal("50000000.00");
    public static final int MIN_DAYS_AHEAD = 30;

    public static final List<String> ICONS = List.of("plane", "house", "laptop", "car", "graduation-cap", "heart-pulse",
            "gift", "shield-check", "gem", "smartphone", "party-popper", "piggy-bank");
    public static final Set<String> THEMES = Set.of("violet", "mint", "sunset", "ocean", "gold");

    private static final double DAY_MS = 86_400_000d;

    private GoalRules() {
    }

    public static Optional<String> nameProblem(String name) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) {
            return Optional.of("Give your goal a name.");
        }
        return n.length() > MAX_NAME ? Optional.of("Keep it under 32 characters.") : Optional.empty();
    }

    /** {@code saved} is what the goal already holds: zero for a new goal. */
    public static Optional<String> targetProblem(BigDecimal target, BigDecimal saved) {
        if (target == null || target.signum() <= 0) {
            return Optional.of("Enter a target amount.");
        }
        if (target.stripTrailingZeros().scale() > 2) {
            return Optional.of("Amounts can have at most 2 decimal places.");
        }
        if (target.compareTo(MIN_TARGET) < 0) {
            return Optional.of("Target must be at least ₹1,000.");
        }
        if (target.compareTo(MAX_TARGET) > 0) {
            return Optional.of("Target can be up to ₹5 crore.");
        }
        if (target.compareTo(saved) < 0) {
            return Optional.of("You have already saved " + inr(saved) + ".");
        }
        return Optional.empty();
    }

    /**
     * The first target date the form offers: 30 days from now, as a UTC date like the app's
     * {@code toISOString().slice(0, 10)}, so the server never refuses a date the form allowed.
     */
    public static LocalDate minTargetDate(Instant now) {
        return LocalDate.ofInstant(now.plus(Duration.ofDays(MIN_DAYS_AHEAD)), ZoneOffset.UTC);
    }

    public static Optional<String> targetDateProblem(LocalDate targetDate, Instant now) {
        if (targetDate == null) {
            return Optional.of("Pick a target date.");
        }
        return targetDate.isBefore(minTargetDate(now)) ? Optional.of("Pick a date at least a month away.")
                : Optional.empty();
    }

    public static Optional<String> monthlyProblem(BigDecimal monthly) {
        if (monthly == null) {
            return Optional.empty();
        }
        if (monthly.signum() < 0) {
            return Optional.of("Monthly saving can't be negative.");
        }
        if (monthly.stripTrailingZeros().scale() > 2) {
            return Optional.of("Amounts can have at most 2 decimal places.");
        }
        return Optional.empty();
    }

    /**
     * The monthly saving the form suggests when none is entered: what is left, spread over the
     * months to the target date (30.44 days each, at least one), rounded up to ₹100. The same
     * double arithmetic as the app's {@code draftSuggestion}; the date is read as UTC midnight,
     * as {@code new Date('2027-06-30')} is.
     */
    public static BigDecimal suggestedMonthly(BigDecimal target, BigDecimal saved, LocalDate targetDate, Instant now) {
        double left = Math.max(0, target.subtract(saved).doubleValue());
        double ms = targetDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - now.toEpochMilli();
        double months = Math.max(1, Math.ceil(ms / (30.44 * DAY_MS)));
        return BigDecimal.valueOf((long) (Math.ceil(left / months / 100) * 100)).setScale(2, RoundingMode.UNNECESSARY);
    }

    /**
     * The monthly saving to store. The app may send its own suggestion, which can round up past a
     * small target (₹1,050 suggests ₹1,100), so the saving is capped at the target rather than refused.
     */
    public static BigDecimal monthlyToStore(BigDecimal monthly, BigDecimal target, BigDecimal saved,
            LocalDate targetDate, Instant now) {
        BigDecimal m = monthly == null ? suggestedMonthly(target, saved, targetDate, now) : monthly;
        return Money.exact(m.min(target));
    }

    // ---- adding money and closing a goal ------------------------------------------------------

    /** The most that can be moved into a goal at a time. */
    public static final BigDecimal FUND_MAX = new BigDecimal("200000.00");

    /** What is left to reach the target; never negative. */
    public static BigDecimal remaining(BigDecimal saved, BigDecimal target) {
        return Money.exact(target.subtract(saved).max(BigDecimal.ZERO));
    }

    /**
     * Checks money moved into a goal, in the app's order. The balance of the account it comes from
     * is checked by the ledger when it is debited, so an amount over both the balance and what is
     * left gets the "left to reach" message here first.
     */
    public static Optional<String> fundProblem(BigDecimal amount, BigDecimal saved, BigDecimal target) {
        if (amount == null || amount.signum() <= 0) {
            return Optional.of("Enter an amount greater than zero.");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            return Optional.of("Amounts can have at most 2 decimal places.");
        }
        if (amount.compareTo(FUND_MAX) > 0) {
            return Optional.of("You can move up to " + inr(FUND_MAX) + " at a time.");
        }
        BigDecimal left = remaining(saved, target);
        if (amount.compareTo(left) > 0) {
            return Optional.of("Only " + inr(left) + " left to reach this goal.");
        }
        return Optional.empty();
    }

    /**
     * A goal holding money is closed only with an account to move it back to. The app always names
     * one; the mock let the money vanish without it, which the server does not.
     */
    public static Optional<String> deleteProblem(BigDecimal saved, String refundTo) {
        return saved.signum() > 0 && (refundTo == null || refundTo.isBlank())
                ? Optional.of("Choose an account to move " + inr(saved) + " back to.")
                : Optional.empty();
    }

    /** The debit entry when money moves into a goal, as the mock writes it. */
    public static final String FUND_SUBTITLE = "Moved to savings goal";
    public static final String FUND_CATEGORY = "investments";
    public static final String FUND_MODE = "IMPS";

    /** The credit entry when a closed goal's money goes back to an account. */
    public static final String REFUND_TITLE = "Money added";
    public static final String REFUND_CATEGORY = "income";
    public static final String REFUND_MODE = "UPI";

    public static String refundSubtitle(String goalName) {
        return "From goal “" + goalName + "”";
    }

    /**
     * Rupees as the savings page writes them ({@code formatINR(v, {decimals: false})}): whole
     * rupees, halves rounded up as Intl does, Indian grouping. ₹1,20,000.50 is "₹1,20,001".
     */
    public static String inr(BigDecimal amount) {
        return Money.format(amount.setScale(0, RoundingMode.HALF_UP));
    }
}
