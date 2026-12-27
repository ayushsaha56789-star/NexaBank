package com.nexabank.cards;

import com.nexabank.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

/**
 * What a customer may do with a card, and what it changes. These are the rules of
 * src/app/features/cards/cards.ts and the mock API ({@code payCard}, {@code redeemCard},
 * {@code blockCard}, {@code replaceCard}). Messages are the app's, so the service can return them
 * as they are.
 */
public final class CardRules {

    /** Rupees one reward point is worth when redeemed as statement credit. */
    public static final BigDecimal POINT_VALUE = new BigDecimal("0.25");
    public static final int MIN_REDEEM_POINTS = 500;

    /** The daily-limit slider runs from ₹5,000 in steps of ₹5,000. */
    public static final BigDecimal MIN_DAILY_LIMIT = new BigDecimal("5000.00");
    public static final BigDecimal DAILY_LIMIT_STEP = new BigDecimal("5000");
    private static final BigDecimal CREDIT_DAILY_CAP = new BigDecimal("500000.00");
    private static final BigDecimal DEBIT_DAILY_CAP = new BigDecimal("200000.00");

    public static final List<String> BLOCK_REASONS = List.of("Lost", "Stolen", "Damaged", "Suspicious activity");

    private CardRules() {
    }

    /** The four switches on the card page. */
    public record Controls(boolean online, boolean international, boolean contactless, boolean atm) {
        /** A blocked card has everything off. */
        public static final Controls NONE = new Controls(false, false, false, false);
    }

    /** The state a redemption leaves: the points spent, the credit given and the new outstanding. */
    public record Redemption(int points, BigDecimal value, BigDecimal usedAfter) {
    }

    /** The outstanding and the minimum due after a card bill payment. */
    public record Payment(BigDecimal usedAfter, BigDecimal minDueAfter) {
    }

    // ---- rewards -------------------------------------------------------------------------------

    public static Optional<String> redeemProblem(String kind, Integer points) {
        if (!"credit".equals(kind)) {
            return Optional.of("Only a credit card earns reward points.");
        }
        if (points == null || points < MIN_REDEEM_POINTS) {
            return Optional.of("You need at least " + MIN_REDEEM_POINTS + " points to redeem.");
        }
        return Optional.empty();
    }

    /**
     * Redeems every point: each is worth ₹0.25, rounded down to whole rupees, and taken off what
     * is owed. The outstanding never goes below zero, so credit beyond it is not kept (as in the app).
     */
    public static Redemption redeem(int points, BigDecimal used) {
        if (points < MIN_REDEEM_POINTS) {
            throw new IllegalArgumentException("You need at least " + MIN_REDEEM_POINTS + " points to redeem.");
        }
        BigDecimal value = POINT_VALUE.multiply(BigDecimal.valueOf(points)).setScale(0, RoundingMode.FLOOR)
                .setScale(2, RoundingMode.UNNECESSARY);
        return new Redemption(points, value, floorAtZero(used.subtract(value)));
    }

    // ---- card bill ------------------------------------------------------------------------------

    public static Optional<String> paymentProblem(String kind, BigDecimal amount, BigDecimal used) {
        if (!"credit".equals(kind)) {
            return Optional.of("Only a credit card has a bill to pay.");
        }
        if (amount == null || amount.signum() <= 0) {
            return Optional.of("Enter an amount greater than zero.");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            return Optional.of("Amounts can have at most 2 decimal places.");
        }
        if (amount.compareTo(used) > 0) {
            return Optional.of("You only owe " + Money.format(used) + ".");
        }
        return Optional.empty();
    }

    /** A null minimum due counts as zero, as in the mock API. */
    public static Payment pay(BigDecimal used, BigDecimal minDue, BigDecimal amount) {
        BigDecimal min = minDue == null ? BigDecimal.ZERO : minDue;
        return new Payment(floorAtZero(used.subtract(amount)), floorAtZero(min.subtract(amount)));
    }

    // ---- daily limit ----------------------------------------------------------------------------

    /** Credit: up to the credit limit, at most ₹5,00,000. Virtual: up to its limit. Debit: ₹2,00,000. */
    public static BigDecimal maxDailyLimit(String kind, BigDecimal creditLimit) {
        BigDecimal max = switch (kind) {
            case "credit" -> creditLimit.min(CREDIT_DAILY_CAP);
            case "virtual" -> creditLimit.max(MIN_DAILY_LIMIT);
            case "debit" -> DEBIT_DAILY_CAP;
            default -> throw new IllegalArgumentException("Unknown card kind: " + kind);
        };
        return max.setScale(2, RoundingMode.HALF_EVEN);
    }

    /**
     * Checks a new daily limit. The app sends the whole card on every change, so the service should
     * call this only when the limit differs from the one stored.
     */
    public static Optional<String> dailyLimitProblem(String kind, BigDecimal creditLimit, BigDecimal requested) {
        BigDecimal max = maxDailyLimit(kind, creditLimit);
        if (requested == null || requested.compareTo(MIN_DAILY_LIMIT) < 0) {
            return Optional.of("The daily limit can't be less than ₹5,000.");
        }
        if (requested.compareTo(max) > 0) {
            return Optional.of("The daily limit for this card can be up to " + Money.format(max) + ".");
        }
        if (requested.remainder(DAILY_LIMIT_STEP).signum() != 0) {
            return Optional.of("Choose a daily limit in steps of ₹5,000.");
        }
        return Optional.empty();
    }

    // ---- block and replace ----------------------------------------------------------------------

    public static Optional<String> blockProblem(String status, String reason) {
        if ("blocked".equals(status)) {
            return Optional.of("This card is already blocked.");
        }
        if (reason == null || !BLOCK_REASONS.contains(reason)) {
            return Optional.of("Choose why you're blocking the card.");
        }
        return Optional.empty();
    }

    /** Only a blocked card is replaced: the app offers it after blocking. */
    public static Optional<String> replaceProblem(String status) {
        return "blocked".equals(status) ? Optional.empty() : Optional.of("Only a blocked card can be replaced.");
    }

    /** A virtual card has no ATM use: the app shows the switch as unavailable. */
    public static Optional<String> controlsProblem(String kind, Controls controls) {
        return "virtual".equals(kind) && controls.atm()
                ? Optional.of("ATM withdrawals are not available on virtual cards.")
                : Optional.empty();
    }

    /**
     * True if a change makes the card usable in more ways: unfreezing it, turning any of the four
     * switches on, or raising the daily limit. Such a change needs a PIN step-up (CARD_CONTROLS),
     * so a taken-over session can't open a frozen or restricted card up. Making the card safer
     * (freezing, a switch off, a lower limit) needs none.
     */
    public static boolean loosens(boolean wasFrozen, boolean frozen, Controls before, Controls after,
            BigDecimal oldLimit, BigDecimal newLimit) {
        return wasFrozen && !frozen
                || after.online() && !before.online()
                || after.international() && !before.international()
                || after.contactless() && !before.contactless()
                || after.atm() && !before.atm()
                || newLimit.compareTo(oldLimit) > 0;
    }

    /** A blocked card stays as it is until it is replaced; freezing or changing it is refused. */
    public static Optional<String> updateProblem(String status) {
        return "blocked".equals(status)
                ? Optional.of("This card is blocked. Activate the replacement to use a card again.")
                : Optional.empty();
    }

    /**
     * A replacement starts unfrozen with online payments on and international use off. Tap to pay
     * is on except for a virtual card; ATM use is on only for a debit card.
     */
    public static Controls controlsAfterReplace(String kind) {
        return new Controls(true, false, !"virtual".equals(kind), "debit".equals(kind));
    }

    private static BigDecimal floorAtZero(BigDecimal amount) {
        return amount.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_EVEN);
    }
}
