package com.nexabank.bills;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import com.nexabank.common.Money;

/**
 * Bill categories, providers, the "fetch bill" simulation and the rules for saving and paying a
 * biller. A port of src/app/features/bills/bills.ts and src/app/core/data/categories.ts.
 *
 * <p>The app works out a new biller's first bill itself and posts it; the server ignores those
 * figures and uses {@link #firstBillAmount} and {@link #firstDueDate}, which give the same numbers.
 * Messages are the app's, so the service can return them as they are.
 */
public final class BillQuotes {

    /** Bills are dated in India time. */
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    /** A bill category: its app label, what its consumer number is called, and its bill range in rupees. */
    public record Category(String id, String label, String consumerLabel, int low, int high) {
    }

    public static final List<Category> CATEGORIES = List.of(
            new Category("electricity", "Electricity", "Consumer number", 900, 4200),
            new Category("mobile", "Mobile", "Mobile number", 399, 1199),
            new Category("broadband", "Broadband", "Account / user ID", 699, 1499),
            new Category("dth", "DTH", "Subscriber ID", 299, 690),
            new Category("gas", "Piped Gas", "Business partner number", 450, 1400),
            new Category("water", "Water", "RR number", 300, 950),
            new Category("insurance", "Insurance", "Policy number", 6200, 24500),
            new Category("fastag", "FASTag", "Vehicle number", 500, 2000),
            new Category("credit-card", "Credit Card", "Last 4 digits of card", 4200, 38000),
            new Category("education", "Education", "Student enrolment ID", 18000, 65000));

    /** The range the app falls back on for a category it has no range for. */
    private static final int DEFAULT_LOW = 500;
    private static final int DEFAULT_HIGH = 2500;

    /** The providers offered when adding a biller. */
    public static final Map<String, List<String>> PROVIDERS = Map.of(
            "electricity", List.of("BESCOM", "Tata Power", "Adani Electricity", "MSEDCL", "TNEB"),
            "mobile", List.of("Jio Postpaid", "Airtel Postpaid", "Vi Postpaid"),
            "broadband", List.of("ACT Fibernet", "Airtel Xstream", "JioFiber", "Hathway"),
            "dth", List.of("Tata Play", "Airtel Digital TV", "Dish TV"),
            "gas", List.of("Indraprastha Gas", "Mahanagar Gas", "Gujarat Gas"),
            "water", List.of("BWSSB", "Delhi Jal Board", "MCGM Water"),
            "insurance", List.of("LIC of India", "HDFC Life", "Star Health"),
            "fastag", List.of("NexaBank FASTag", "Paytm FASTag", "ICICI FASTag"),
            "credit-card", List.of("NexaOne Metal", "Other bank card"),
            "education", List.of("Delhi Public School", "Amity University", "BYJU’S"));

    /** Categories where the customer chooses how much to pay. */
    public static final Set<String> FLEXIBLE = Set.of("credit-card", "fastag", "mobile");

    /** The most one bill payment can be. */
    public static final BigDecimal MAX_PAYMENT = new BigDecimal("200000.00");
    public static final int MAX_NICKNAME = 24;

    /** A prepaid recharge plan. {@code tag} is "Popular", "Best value" or null. */
    public record Plan(int price, String validity, String data, String perks, String tag) {
    }

    public static final List<Plan> PLANS = List.of(
            new Plan(199, "28 days", "1.5 GB/day", "Unlimited calls · 100 SMS/day", null),
            new Plan(299, "28 days", "2 GB/day", "Unlimited calls · OTT pack", "Popular"),
            new Plan(719, "84 days", "2 GB/day", "Unlimited calls · 100 SMS/day", "Best value"),
            new Plan(2999, "365 days", "2.5 GB/day", "Unlimited calls · Annual pack", null));

    public static final List<String> OPERATORS = List.of("Jio", "Airtel", "Vi");

    /** What JavaScript's trim() and \s treat as white space. */
    private static final String JS_SPACE = "[\\s\\p{Z}\\uFEFF]";
    private static final Pattern EDGE_SPACE = Pattern.compile("^" + JS_SPACE + "+|" + JS_SPACE + "+$");
    private static final Pattern ANY_SPACE = Pattern.compile(JS_SPACE);
    private static final Pattern MOBILE = Pattern.compile("[6-9]\\d{9}");
    private static final Pattern CARD_LAST4 = Pattern.compile("\\d{4}");
    private static final Pattern VEHICLE = Pattern.compile(
            "[A-Z]{2}" + JS_SPACE + "?\\d{1,2}" + JS_SPACE + "?[A-Z]{1,3}" + JS_SPACE + "?\\d{4}", Pattern.CASE_INSENSITIVE);
    private static final Pattern BILL_NUMBER = Pattern.compile("[A-Za-z0-9-]{6,16}");

    private BillQuotes() {
    }

    public static Optional<Category> category(String id) {
        return CATEGORIES.stream().filter(c -> c.id().equals(id)).findFirst();
    }

    // ---- a new biller ---------------------------------------------------------------------------

    /** How a consumer number is stored: trimmed and in capitals. */
    public static String normalizeConsumer(String raw) {
        return trim(raw).toUpperCase(Locale.ROOT);
    }

    /**
     * The first bill the "biller" returns for a new consumer number: a fixed amount in the
     * category's range, a multiple of ₹10, the same every time for the same number.
     */
    public static BigDecimal firstBillAmount(String categoryId, String consumer) {
        Optional<Category> category = category(categoryId);
        return amount(category.map(Category::low).orElse(DEFAULT_LOW), category.map(Category::high).orElse(DEFAULT_HIGH),
                seed(normalizeConsumer(consumer)));
    }

    /** The same double arithmetic, in the same order, as the app; Math.round rounds halves up in both. */
    static BigDecimal amount(int low, int high, int seed) {
        long tens = Math.round((low + (seed % 1000) / 1000.0 * (high - low)) / 10);
        return BigDecimal.valueOf(tens * 10).setScale(2, RoundingMode.UNNECESSARY);
    }

    /** The first bill falls due ten days from today, at 10 am in India. */
    public static Instant firstDueDate(Instant now) {
        return now.atZone(ZONE).toLocalDate().plusDays(10).atTime(LocalTime.of(10, 0)).atZone(ZONE).toInstant();
    }

    /** The app's hash: start at 7, then {@code (s × 31 + char) mod 100000} for each character. */
    static int seed(String consumer) {
        int[] seed = {7};
        consumer.codePoints().forEach(cp -> {
            // JavaScript spreads a string into code points, then takes the first UTF-16 unit of each.
            int unit = Character.isSupplementaryCodePoint(cp) ? Character.highSurrogate(cp) : cp;
            seed[0] = (seed[0] * 31 + unit) % 100_000;
        });
        return seed[0];
    }

    /** The nickname used when the customer leaves it blank, such as "Electricity · BESCOM". */
    public static String defaultNickname(String categoryId, String provider) {
        String label = category(categoryId).map(Category::label).orElse(categoryId);
        return label + " · " + provider;
    }

    public static String nicknameOrDefault(String nickname, String categoryId, String provider) {
        String trimmed = nickname == null ? "" : trim(nickname);
        return trimmed.isEmpty() ? defaultNickname(categoryId, provider) : trimmed;
    }

    // ---- checks when saving a biller -----------------------------------------------------------

    /** A provider from the list for the category, or a prepaid operator for mobile. */
    public static Optional<String> providerProblem(String categoryId, String provider) {
        if (category(categoryId).isEmpty()) {
            return Optional.of("Choose a bill category.");
        }
        boolean known = provider != null && (PROVIDERS.getOrDefault(categoryId, List.of()).contains(provider)
                || "mobile".equals(categoryId) && OPERATORS.stream().anyMatch(op -> provider.equals(prepaidProvider(op))));
        return known ? Optional.empty() : Optional.of("Choose your provider.");
    }

    /** Checks the consumer number in the order the app does. */
    public static Optional<String> consumerProblem(String categoryId, String consumer) {
        String n = consumer == null ? "" : trim(consumer);
        if (n.isEmpty()) {
            String label = category(categoryId).map(Category::consumerLabel).orElse("Consumer number");
            return Optional.of("Enter your " + label.toLowerCase(Locale.ROOT) + ".");
        }
        String compact = withoutSpaces(n);
        return switch (categoryId == null ? "" : categoryId) {
            case "mobile" -> MOBILE.matcher(compact).matches() ? Optional.empty()
                    : Optional.of("Enter a valid 10-digit mobile number.");
            case "credit-card" -> CARD_LAST4.matcher(n).matches() ? Optional.empty()
                    : Optional.of("Enter the last 4 digits of the card.");
            case "fastag" -> VEHICLE.matcher(n).matches() ? Optional.empty()
                    : Optional.of("Enter a vehicle number like KA 01 AB 1234.");
            default -> BILL_NUMBER.matcher(compact).matches() ? Optional.empty()
                    : Optional.of("Use 6–16 letters or digits, as printed on your bill.");
        };
    }

    public static Optional<String> nicknameProblem(String nickname) {
        return nickname != null && trim(nickname).length() > MAX_NICKNAME
                ? Optional.of("Keep the nickname under 24 characters.")
                : Optional.empty();
    }

    /** The app counts a biller as already saved when the provider matches and the numbers match without spaces. */
    public static boolean sameConsumer(String a, String b) {
        return withoutSpaces(a).equals(withoutSpaces(b));
    }

    public static final String DUPLICATE = "This biller is already saved.";

    // ---- paying a bill --------------------------------------------------------------------------

    /** The customer picks the amount for flexible categories and for a biller with nothing due. */
    public static boolean isFlexible(String categoryId, BigDecimal amountDue) {
        return FLEXIBLE.contains(categoryId) || amountDue.signum() == 0;
    }

    /**
     * The most that can be paid early on a fixed-amount bill with nothing due ("Pay early" in the
     * app): the largest bill the category produces. Without it a paid electricity bill would take
     * any amount up to the per-payment limit.
     */
    public static BigDecimal maxAdvance(String categoryId) {
        return BigDecimal.valueOf(category(categoryId).map(Category::high).orElse(DEFAULT_HIGH))
                .setScale(2, RoundingMode.UNNECESSARY);
    }

    /**
     * Any other bill is paid in full: the app does not let the amount be changed. One with nothing
     * due can be paid early, up to {@link #maxAdvance}.
     */
    public static Optional<String> paymentProblem(String categoryId, BigDecimal amountDue, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            return Optional.of("Enter an amount greater than zero.");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            return Optional.of("Amounts can have at most 2 decimal places.");
        }
        if (amount.compareTo(MAX_PAYMENT) > 0) {
            return Optional.of("Bill payments are limited to ₹2,00,000 per transaction.");
        }
        if (!isFlexible(categoryId, amountDue) && amount.compareTo(amountDue) != 0) {
            return Optional.of("Pay the full amount due on this bill.");
        }
        if (!FLEXIBLE.contains(categoryId) && amountDue.signum() == 0 && amount.compareTo(maxAdvance(categoryId)) > 0) {
            return Optional.of("Nothing is due on this bill. You can pay up to "
                    + Money.format(maxAdvance(categoryId)) + " in advance.");
        }
        return Optional.empty();
    }

    // ---- prepaid recharge ---------------------------------------------------------------------

    public static boolean isMobileNumber(String digits) {
        return digits != null && MOBILE.matcher(digits).matches();
    }

    /** The app's operator guess: the sum of the digits, modulo 3, picks Jio, Airtel or Vi. */
    public static String operatorFor(String digits) {
        if (!isMobileNumber(digits)) {
            throw new IllegalArgumentException("Enter a valid 10-digit mobile number.");
        }
        int sum = digits.chars().map(c -> c - '0').sum();
        return OPERATORS.get(sum % OPERATORS.size());
    }

    public static String prepaidProvider(String operator) {
        return operator + " Prepaid";
    }

    /** A prepaid number is saved as a mobile biller named after its last four digits. */
    public static String prepaidNickname(String digits) {
        return "Prepaid " + digits.substring(digits.length() - 4);
    }

    /** "98450 12345", as the app stores a prepaid number. */
    public static String prettyPhone(String digits) {
        return digits.length() == 10 ? digits.substring(0, 5) + " " + digits.substring(5) : digits;
    }

    public static Optional<Plan> plan(BigDecimal price) {
        return PLANS.stream().filter(p -> BigDecimal.valueOf(p.price()).compareTo(price) == 0).findFirst();
    }

    private static String trim(String s) {
        return EDGE_SPACE.matcher(s).replaceAll("");
    }

    private static String withoutSpaces(String s) {
        return ANY_SPACE.matcher(s).replaceAll("");
    }
}
