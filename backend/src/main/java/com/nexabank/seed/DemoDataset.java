package com.nexabank.seed;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The demo customer's banking data: a pure-Java port of the frontend mock
 * (src/app/core/data/mock-data.ts), so a user on the real server sees the same demo the app
 * shows in mock mode.
 *
 * <p>No Spring and no JPA: the seeder turns these records into rows. Keys such as "acc-sav",
 * "card-credit" or "p1" are local to the dataset; the seeder maps them to real ids.
 *
 * <p>The transaction history uses the mock's mulberry32 generator and seed, and calls it in the
 * same order, so for the same clock it is the same history, reference numbers included. Dates
 * are relative to the clock in India time (Asia/Kolkata). Money is {@link BigDecimal} with
 * scale 2.
 */
public record DemoDataset(
        SeedProfile profile,
        List<SeedAccount> accounts,
        List<SeedTransaction> transactions,
        List<SeedPayee> payees,
        List<SeedUpiContact> upiContacts,
        List<SeedCard> cards,
        List<SeedBiller> billers,
        List<SeedGoal> goals,
        List<SeedNotification> notifications,
        Map<String, BigDecimal> budgets) {

    /** Every date in the dataset is local to India. */
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    /** The seed of the mock's generator: the history matches the mock only with this seed. */
    public static final int SEED = 48213907;

    public static final String DEMO_FIRST_NAME = "Aarav";
    public static final String DEMO_LAST_NAME = "Sharma";

    public DemoDataset {
        accounts = List.copyOf(accounts);
        transactions = List.copyOf(transactions);
        payees = List.copyOf(payees);
        upiContacts = List.copyOf(upiContacts);
        cards = List.copyOf(cards);
        billers = List.copyOf(billers);
        goals = List.copyOf(goals);
        notifications = List.copyOf(notifications);
        budgets = Collections.unmodifiableMap(new LinkedHashMap<>(budgets));
    }

    /**
     * Builds the dataset for a customer, as of {@code clock}'s now.
     *
     * <p>The customer's name goes on the profile, on the cards (in capitals) and into the UPI id
     * ({@code firstname@nexa}, letters only, like the mock). Everything else is the demo
     * customer's, as in the mock, where a new user sees the demo data under their own name.
     */
    public static DemoDataset create(Clock clock, String firstName, String lastName) {
        Objects.requireNonNull(clock, "clock");
        String first = Objects.requireNonNull(firstName, "firstName").trim();
        String last = lastName == null ? "" : lastName.trim();
        // JavaScript dates have millisecond precision: keep the same, so "after now" agrees.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        LocalDate today = LocalDate.ofInstant(now, ZONE);
        String holder = (first + " " + last).trim().toUpperCase(Locale.ROOT);

        return new DemoDataset(
                seedProfile(first, last),
                seedAccounts(),
                new History(now).generate(),
                seedPayees(today),
                seedUpiContacts(),
                seedCards(today, holder),
                seedBillers(today),
                seedGoals(),
                seedNotifications(today),
                seedBudgets());
    }

    // ---- fixed demo data --------------------------------------------------------------------

    private static SeedProfile seedProfile(String first, String last) {
        return new SeedProfile(
                first,
                last,
                "aarav.sharma@example.com",
                "+91 90000 00000",
                LocalDate.parse("1994-08-17"),
                "ABCDE1234F",
                "42, 5th Cross, Koramangala 4th Block",
                "Bengaluru, Karnataka 560034",
                upiHandle(first),
                "verified",
                "Premier",
                LocalDate.parse("2021-03-14"));
    }

    /** The mock's rule: the first name in lower case, letters only, then "@nexa". */
    static String upiHandle(String firstName) {
        String local = firstName.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        return (local.isEmpty() ? "customer" : local) + "@nexa";
    }

    private static List<SeedAccount> seedAccounts() {
        String nominee = "Sunita Sharma (Mother)";
        return List.of(
                new SeedAccount("acc-sav", "savings", "NexaOne Savings", "50100248214821", "NEXA0001024",
                        "Koramangala, Bengaluru", money("482350.75"), rate("3.5"), LocalDate.parse("2021-03-14"),
                        nominee, null, null, true),
                new SeedAccount("acc-sal", "salary", "Salary Account", "50100391027730", "NEXA0001024",
                        "Koramangala, Bengaluru", money("126480.2"), rate("3.0"), LocalDate.parse("2022-07-01"),
                        nominee, null, null, false),
                new SeedAccount("acc-fd", "fixed-deposit", "Fixed Deposit · 444 days", "70200118450092",
                        "NEXA0001024", "Koramangala, Bengaluru", money("500000"), rate("7.25"),
                        LocalDate.parse("2026-05-12"), nominee, LocalDate.parse("2027-07-30"), money("545120"), false));
    }

    private static List<SeedPayee> seedPayees(LocalDate today) {
        return List.of(
                new SeedPayee("p1", "Priya Sharma", "Sister", "HDFC Bank", "50100482917734", "HDFC0000000",
                        "priya.sharma@nexa", true, daysFromNow(today, -6)),
                new SeedPayee("p2", "Sunita Sharma", "Mom", "State Bank of India", "32019457780", "SBIN0000000",
                        "sunita.s@nexa", true, daysFromNow(today, -25)),
                new SeedPayee("p3", "Rajesh Gupta", "Landlord", "ICICI Bank", "004501558820", "ICIC0000000",
                        null, true, daysFromNow(today, -8)),
                new SeedPayee("p4", "Rohan Verma", null, "Axis Bank", "918010045522871", "UTIB0000000",
                        "rohanv@nexa", false, daysFromNow(today, -14)),
                new SeedPayee("p5", "Ananya Iyer", null, "Kotak Mahindra Bank", "7412093381", "KKBK0000000",
                        "ananya.iyer@nexa", false, null),
                new SeedPayee("p6", "Kabir Malhotra", null, "Yes Bank", "061490100003127", "YESB0000000",
                        null, false, daysFromNow(today, -41)));
    }

    private static List<SeedUpiContact> seedUpiContacts() {
        return List.of(
                new SeedUpiContact("Priya Sharma", "priya.sharma@nexa", 280),
                new SeedUpiContact("Rohan Verma", "rohanv@nexa", 210),
                new SeedUpiContact("Ananya Iyer", "ananya.iyer@nexa", 330),
                new SeedUpiContact("Vikram Nair", "vikram.nair@nexa", 160),
                new SeedUpiContact("Meera Kapoor", "meerak@nexa", 30),
                new SeedUpiContact("Arjun Reddy", "arjun.r@nexa", 250),
                new SeedUpiContact("Sneha Patil", "sneha.patil@nexa", 190));
    }

    private static List<SeedCard> seedCards(LocalDate today, String holder) {
        return List.of(
                new SeedCard("card-credit", "credit", "NexaOne Metal", "visa", "4417", holder, "08/30", "obsidian",
                        money("500000"), money("68420.5"), money("200000"), 24580, daysFromNow(today, 12),
                        money("3421"), false, true, false, true, false, null),
                new SeedCard("card-debit", "debit", "Platinum Debit", "rupay", "8023", holder, "11/29", "aurora",
                        money("0"), money("0"), money("100000"), null, null, null,
                        false, true, false, true, true, "acc-sav"),
                new SeedCard("card-virtual", "virtual", "Virtual Shopping Card", "mastercard", "1290", holder, "03/28",
                        "mint", money("25000"), money("6240"), money("25000"), null, null, null,
                        false, true, true, false, false, "acc-sav"));
    }

    private static List<SeedBiller> seedBillers(LocalDate today) {
        return List.of(
                new SeedBiller("electricity", "BESCOM", "7704219983", "Home electricity", money("2340"),
                        daysFromNow(today, 3), "due", false),
                new SeedBiller("mobile", "Jio Postpaid", "90000 00000", "My Jio", money("699"),
                        daysFromNow(today, 6), "due", true),
                new SeedBiller("broadband", "ACT Fibernet", "112093847", "Home Wi-Fi", money("1180"),
                        daysFromNow(today, -2), "overdue", false),
                new SeedBiller("dth", "Tata Play", "1029384756", "Living room TV", money("420"),
                        daysFromNow(today, 14), "due", false),
                new SeedBiller("gas", "Indraprastha Gas", "6000193284", "Kitchen gas", money("0"),
                        daysFromNow(today, 22), "paid", true),
                new SeedBiller("insurance", "LIC of India", "482019374", "Term plan", money("18450"),
                        daysFromNow(today, 19), "due", false));
    }

    private static List<SeedGoal> seedGoals() {
        return List.of(
                new SeedGoal("Japan trip 2027", "plane", money("350000"), money("142000"),
                        LocalDate.parse("2027-10-01"), "sunset", money("23000"), LocalDate.parse("2026-02-10")),
                new SeedGoal("Emergency fund", "shield-check", money("600000"), money("435000"),
                        LocalDate.parse("2027-03-31"), "mint", money("48000"), LocalDate.parse("2025-06-01")),
                new SeedGoal("New MacBook Pro", "laptop", money("240000"), money("198500"),
                        LocalDate.parse("2027-01-15"), "ocean", money("15000"), LocalDate.parse("2026-06-20")),
                new SeedGoal("Home down payment", "house", money("2500000"), money("680000"),
                        LocalDate.parse("2029-12-31"), "violet", money("52000"), LocalDate.parse("2025-01-05")));
    }

    private static List<SeedNotification> seedNotifications(LocalDate today) {
        return List.of(
                new SeedNotification("credit", "Salary credited",
                        "₹1,86,500.00 credited to your Salary Account from Zentrix Technologies.",
                        daysFromNow(today, 0, 9, 12), false, "/app/accounts"),
                new SeedNotification("reminder", "BESCOM bill due in 3 days",
                        "Pay ₹2,340 before the due date to avoid a late fee.",
                        daysFromNow(today, 0, 8, 0), false, "/app/bills"),
                new SeedNotification("security", "New login from Chrome on Windows",
                        "Bengaluru, IN · If this wasn’t you, secure your account now.",
                        daysFromNow(today, -1, 21, 40), false, "/app/settings"),
                new SeedNotification("offer", "10% cashback on IndiGo flights",
                        "Use your NexaOne Metal card. Valid till 31 Dec.",
                        daysFromNow(today, -2, 12, 0), true, "/app/cards"),
                new SeedNotification("info", "Your FD rate just went up",
                        "Earn 7.25% p.a. on 444-day deposits. Senior citizens earn 7.75%.",
                        daysFromNow(today, -4, 10, 30), true, "/app/savings"));
    }

    private static Map<String, BigDecimal> seedBudgets() {
        Map<String, BigDecimal> b = new LinkedHashMap<>();
        b.put("food", money("14000"));
        b.put("groceries", money("12000"));
        b.put("shopping", money("15000"));
        b.put("travel", money("8000"));
        b.put("entertainment", money("4000"));
        b.put("bills", money("6500"));
        b.put("health", money("4500"));
        b.put("fuel", money("6000"));
        return b;
    }

    // ---- transaction history ----------------------------------------------------------------

    private record Merchant(String title, String subtitle, String category, int min, int max, String mode, int weight) {
    }

    private static final List<Merchant> MERCHANTS = List.of(
            new Merchant("Swiggy", "Food delivery", "food", 180, 890, "UPI", 9),
            new Merchant("Zomato", "Food delivery", "food", 220, 1150, "UPI", 7),
            new Merchant("Blue Tokai Coffee", "Indiranagar", "food", 240, 620, "Card", 4),
            new Merchant("Toit Brewpub", "Dining out", "food", 1800, 4600, "Card", 1),
            new Merchant("BigBasket", "Groceries", "groceries", 900, 3800, "UPI", 4),
            new Merchant("Zepto", "10-min delivery", "groceries", 240, 1250, "UPI", 6),
            new Merchant("Blinkit", "Quick commerce", "groceries", 199, 1400, "UPI", 4),
            new Merchant("Amazon.in", "Online shopping", "shopping", 499, 6999, "Card", 5),
            new Merchant("Myntra", "Fashion", "shopping", 799, 4599, "Card", 2),
            new Merchant("Croma", "Electronics", "shopping", 2499, 14999, "Card", 1),
            new Merchant("Uber", "Ride", "travel", 160, 720, "UPI", 6),
            new Merchant("Ola", "Ride", "travel", 150, 640, "UPI", 3),
            new Merchant("Namma Metro", "Metro card top-up", "travel", 300, 500, "UPI", 2),
            new Merchant("IRCTC", "Train tickets", "travel", 650, 3200, "Card", 1),
            new Merchant("PVR INOX", "Movies", "entertainment", 450, 1400, "Card", 2),
            new Merchant("BookMyShow", "Events", "entertainment", 300, 2200, "UPI", 1),
            new Merchant("Apollo Pharmacy", "Medicines", "health", 180, 2200, "UPI", 2),
            new Merchant("Indian Oil", "Fuel", "fuel", 1500, 3500, "Card", 2));

    private static final int[] ATM_AMOUNTS = {2000, 3000, 5000};

    /**
     * About six months of history ending now: generateTransactions() in the mock.
     *
     * <p>The order of the generator calls is what makes the history match, so each step draws
     * its numbers in the order the JavaScript evaluates them: the time first (hour, then minute),
     * then the amount, then the reference, which is drawn only for a line that is kept.
     */
    private static final class History {

        private final Mulberry32 r = new Mulberry32(SEED);
        private final List<SeedTransaction> txns = new ArrayList<>();
        private final Instant now;
        private final LocalDate today;

        History(Instant now) {
            this.now = now;
            this.today = LocalDate.ofInstant(now, ZONE);
        }

        List<SeedTransaction> generate() {
            for (int back = 5; back >= 0; back--) {
                LocalDate month = today.withDayOfMonth(1).minusMonths(back);
                int lastDay = back == 0 ? today.getDayOfMonth() : month.lengthOfMonth();
                String monthName = month.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
                Instant d;

                push(at(month, 1, 9), "Zentrix Technologies Pvt Ltd", "Salary · " + monthName, "income",
                        186500, "credit", "NEFT", "acc-sal");
                push(at(month, 2), "Rajesh Gupta", "House rent", "rent", 34000, "debit", "IMPS", "acc-sal");
                push(at(month, 5, 7), "Nexa Flexi Cap Fund", "SIP auto-debit", "investments", 15000, "debit",
                        "Auto-debit", "acc-sal");
                push(at(month, 5, 7), "Nexa Nifty 50 Index Fund", "SIP auto-debit", "investments", 10000, "debit",
                        "Auto-debit", "acc-sal");
                push(at(month, 7), "Netflix", "Subscription", "entertainment", 649, "debit", "Card", "acc-sav");
                push(at(month, 8), "Spotify", "Subscription", "entertainment", 119, "debit", "Card", "acc-sav");
                d = at(month, 9);
                push(d, "BESCOM", "Electricity bill", "bills", Math.round(1800 + r.next() * 800), "debit", "UPI",
                        "acc-sav");
                push(at(month, 11), "Jio Postpaid", "Mobile bill", "bills", 699, "debit", "Auto-debit", "acc-sav");
                push(at(month, 12), "ACT Fibernet", "Broadband", "bills", 1180, "debit", "UPI", "acc-sav");
                push(at(month, 14), "Cult.fit", "Membership", "health", 1999, "debit", "Card", "acc-sav");
                push(at(month, 15), "Sunita Sharma", "Transfer to Mom", "transfers", 10000, "debit", "IMPS",
                        "acc-sav");
                if (r.next() > 0.4) {
                    d = at(month, 18);
                    push(d, "Kaveri Design Studio", "Freelance payment", "income",
                            Math.round((22000 + r.next() * 26000) / 100) * 100, "credit", "IMPS", "acc-sav");
                }
                if (r.next() > 0.5) {
                    d = at(month, 20);
                    push(d, "ATM withdrawal", "NexaBank ATM, Koramangala", "transfers", ATM_AMOUNTS[r.below(3)],
                            "debit", "ATM", "acc-sav");
                }
                d = at(month, 22);
                push(d, "NexaOne Cashback", "Rewards credited", "income", Math.round(120 + r.next() * 680), "credit",
                        "Card", "acc-sav");

                int count = 22 + r.below(10);
                for (int i = 0; i < count; i++) {
                    Merchant t = weightedPick(r.next());
                    long amount = Math.round(t.min() + r.next() * (t.max() - t.min()));
                    int day = 1 + r.below(lastDay);
                    push(at(month, day), t.title(), t.subtitle(), t.category(), amount, "debit", t.mode(), "acc-sav");
                }
            }

            // A pending and a failed transaction for realism
            push(now.minus(Duration.ofMinutes(42)), "Amazon.in", "Online shopping", "shopping", 2349, "debit",
                    "Card", "acc-sav", "pending");
            push(now.minus(Duration.ofHours(30)), "IndiGo", "Flight booking", "travel", 8640, "debit", "Card",
                    "acc-sav", "failed");

            // Newest first. List.sort is stable, like Array.prototype.sort, so equal times keep their order.
            txns.sort(Comparator.comparing(SeedTransaction::date).reversed());
            return txns;
        }

        /** {@code at(y, m, d)}: a random time of day, 08:00 to 21:59. */
        private Instant at(LocalDate month, int day) {
            int hour = 8 + r.below(14);
            return at(month, day, hour);
        }

        /** {@code at(y, m, d, h)}: the given hour, a random minute. */
        private Instant at(LocalDate month, int day, int hour) {
            int minute = r.below(60);
            return month.withDayOfMonth(day).atTime(hour, minute).atZone(ZONE).toInstant();
        }

        private void push(Instant date, String title, String subtitle, String category, long amount, String type,
                String mode, String accountKey) {
            push(date, title, subtitle, category, amount, type, mode, accountKey, "success");
        }

        private void push(Instant date, String title, String subtitle, String category, long amount, String type,
                String mode, String accountKey, String status) {
            if (date.isAfter(now)) {
                return;
            }
            txns.add(new SeedTransaction(accountKey, date, title, subtitle, category, money(amount), type, mode,
                    status, reference(mode)));
        }

        private Merchant weightedPick(double rand) {
            int total = 0;
            for (Merchant m : MERCHANTS) {
                total += m.weight();
            }
            double x = rand * total;
            for (Merchant m : MERCHANTS) {
                x -= m.weight();
                if (x <= 0) {
                    return m;
                }
            }
            return MERCHANTS.getLast();
        }

        /** refFor() in the mock: the reference number's shape depends on the payment mode. */
        private String reference(String mode) {
            return switch (mode) {
                case "UPI", "IMPS" -> digits(12);
                case "NEFT" -> "NEXAN" + digits(11);
                case "RTGS" -> "NEXAR" + digits(16);
                default -> "NX" + digits(10);
            };
        }

        private String digits(int n) {
            StringBuilder s = new StringBuilder(n);
            for (int i = 0; i < n; i++) {
                s.append(r.below(10));
            }
            return s.toString();
        }
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** {@code daysFromNow(d)}: India date + d days, at 10:00 India time. */
    private static Instant daysFromNow(LocalDate today, int days) {
        return daysFromNow(today, days, 10, 0);
    }

    /** {@code daysFromNow(d, h, m)}: India date + d days, at h:m India time. */
    private static Instant daysFromNow(LocalDate today, int days, int hour, int minute) {
        return today.plusDays(days).atTime(hour, minute).atZone(ZONE).toInstant();
    }

    private static BigDecimal money(String amount) {
        return new BigDecimal(amount).setScale(2);
    }

    private static BigDecimal money(long amount) {
        return BigDecimal.valueOf(amount, 0).setScale(2);
    }

    private static BigDecimal rate(String percent) {
        return new BigDecimal(percent).setScale(2);
    }
}
