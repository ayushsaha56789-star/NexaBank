package com.nexabank.deposits;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The fixed-deposit rate card and maturity maths.
 *
 * <p>This mirrors {@code FD_SLABS}, {@code fdRate} and {@code fdMaturity} in
 * {@code src/app/features/savings/savings.ts}, so the maturity amount the app previews is the one
 * the server books. The server never takes the rate from the request: it looks it up here, and
 * the senior-citizen bonus comes from the customer's date of birth, not from a toggle.
 */
public final class FdRates {

    /** One row of the rate card: terms from {@code minMonths} to {@code maxMonths}, both included. */
    public record Slab(int minMonths, int maxMonths, BigDecimal rate, String label) {
        boolean covers(int months) {
            return months >= minMonths && months <= maxMonths;
        }
    }

    /** Interest a year, in percent, for regular deposits. */
    public static final List<Slab> SLABS = List.of(
            new Slab(6, 11, new BigDecimal("6.50"), "6–11 months"),
            new Slab(12, 14, new BigDecimal("6.90"), "12–14 months"),
            new Slab(15, 15, new BigDecimal("7.25"), "444 days special"),
            new Slab(16, 23, new BigDecimal("7.00"), "16–23 months"),
            new Slab(24, 35, new BigDecimal("7.10"), "2–3 years"),
            new Slab(36, 60, new BigDecimal("6.75"), "3–5 years"));

    /** Added to the slab rate for customers aged 60 or more on the day the deposit opens. */
    public static final BigDecimal SENIOR_BONUS = new BigDecimal("0.50");
    public static final int SENIOR_AGE = 60;

    public static final int MIN_MONTHS = 6;
    public static final int MAX_MONTHS = 60;
    public static final BigDecimal MIN_AMOUNT = new BigDecimal("10000.00");
    /** The most that can be opened online; more needs a branch visit. */
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000.00");

    /** Interest compounds every quarter: (1 + rate / 400) per quarter. */
    private static final BigDecimal QUARTERLY_DIVISOR = BigDecimal.valueOf(400);
    /** Working precision; the result is rounded to paise only at the end. */
    private static final MathContext MC = new MathContext(40, RoundingMode.HALF_EVEN);

    private FdRates() {
    }

    /** What a deposit pays, worked out on the day it opens. */
    public record Quote(
            BigDecimal principal,
            int months,
            BigDecimal rate,
            boolean senior,
            String slab,
            BigDecimal maturityAmount,
            BigDecimal interest,
            LocalDate openedOn,
            LocalDate maturityDate) {
    }

    /**
     * Checks a request to open a deposit. The message is the one the app shows, so the service can
     * return it as is.
     */
    public static Optional<String> problem(BigDecimal amount, int months) {
        return amountProblem(amount).or(() -> termProblem(months));
    }

    public static Optional<String> amountProblem(BigDecimal amount) {
        if (amount == null || amount.compareTo(MIN_AMOUNT) < 0) {
            return Optional.of("The minimum deposit is ₹10,000.");
        }
        if (amount.compareTo(MAX_AMOUNT) > 0) {
            return Optional.of("You can open up to ₹10,00,000 online. Visit a branch for more.");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            return Optional.of("Amounts can have at most 2 decimal places.");
        }
        return Optional.empty();
    }

    /** {@code months} may be null, when the request left it out. */
    public static Optional<String> termProblem(Integer months) {
        return months == null || months < MIN_MONTHS || months > MAX_MONTHS
                ? Optional.of("Choose a term between 6 and 60 months.")
                : Optional.empty();
    }

    /**
     * Quotes a deposit opened on {@code openedOn}, which should be today's date in India.
     *
     * @param dateOfBirth the customer's date of birth, or null if it is not known (no senior bonus)
     * @throws IllegalArgumentException with the app's message if {@link #problem} finds one
     */
    public static Quote quote(BigDecimal amount, int months, LocalDate dateOfBirth, LocalDate openedOn) {
        Objects.requireNonNull(openedOn, "openedOn");
        problem(amount, months).ifPresent(message -> {
            throw new IllegalArgumentException(message);
        });
        BigDecimal principal = amount.setScale(2, RoundingMode.UNNECESSARY);
        boolean senior = isSenior(dateOfBirth, openedOn);
        BigDecimal rate = rate(months, senior);
        BigDecimal maturity = maturityAmount(principal, months, rate);
        return new Quote(principal, months, rate, senior, slab(months).label(), maturity,
                maturity.subtract(principal), openedOn, maturityDate(openedOn, months));
    }

    // ---- the debit entry and the new deposit account, as the mock writes them ------------------

    public static final String OPEN_TITLE = "Fixed Deposit opened";
    public static final String OPEN_CATEGORY = "investments";
    public static final String OPEN_MODE = "IMPS";

    /** "12 months @ 7.25% p.a.", the rate written as JavaScript writes a number (7.5, not 7.50). */
    public static String openSubtitle(int months, BigDecimal rate) {
        return months + " months @ " + rate.stripTrailingZeros().toPlainString() + "% p.a.";
    }

    /** The new deposit's account name, such as "Fixed Deposit · 12 months". */
    public static String accountName(int months) {
        return "Fixed Deposit · " + months + " months";
    }

    /** The slab for a term of 6 to 60 months. */
    public static Slab slab(int months) {
        return SLABS.stream().filter(s -> s.covers(months)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No rate for a term of " + months + " months"));
    }

    /** The yearly rate in percent with two decimals, such as 7.25 or 7.75 for a senior citizen. */
    public static BigDecimal rate(int months, boolean senior) {
        BigDecimal rate = slab(months).rate();
        return (senior ? rate.add(SENIOR_BONUS) : rate).setScale(2, RoundingMode.UNNECESSARY);
    }

    /** True if the customer has turned 60 by {@code on}. An unknown date of birth is not senior. */
    public static boolean isSenior(LocalDate dateOfBirth, LocalDate on) {
        return dateOfBirth != null && !dateOfBirth.isAfter(on)
                && Period.between(dateOfBirth, on).getYears() >= SENIOR_AGE;
    }

    /**
     * {@code principal × (1 + rate/400)^(months/3)}, rounded to paise with halves going up, as the
     * app rounds its preview (₹1,00,000 for 6 months at 7% is ₹1,03,530.625, shown as ₹1,03,530.63).
     *
     * <p>When the term is not a whole number of quarters, the power is taken as the cube root of
     * {@code (1 + rate/400)^months}, at 40 significant digits.
     */
    public static BigDecimal maturityAmount(BigDecimal principal, int months, BigDecimal rate) {
        if (months <= 0) {
            throw new IllegalArgumentException("months must be positive");
        }
        BigDecimal perQuarter = BigDecimal.ONE.add(rate.divide(QUARTERLY_DIVISOR, MC));
        BigDecimal growth = months % 3 == 0
                ? perQuarter.pow(months / 3, MC)
                : cubeRoot(perQuarter.pow(months, MC));
        return principal.multiply(growth, MC).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * The day the deposit matures. A deposit opened on 31 August for 6 months matures on the last
     * day of February.
     */
    public static LocalDate maturityDate(LocalDate openedOn, int months) {
        return openedOn.plusMonths(months);
    }

    /** Newton's method from a double guess; each step doubles the correct digits. */
    private static BigDecimal cubeRoot(BigDecimal x) {
        BigDecimal three = BigDecimal.valueOf(3);
        BigDecimal y = new BigDecimal(Math.cbrt(x.doubleValue()), MC);
        for (int i = 0; i < 8; i++) {
            BigDecimal next = y.add(y).add(x.divide(y.multiply(y, MC), MC)).divide(three, MC);
            if (next.compareTo(y) == 0) {
                break;
            }
            y = next;
        }
        return y;
    }
}
