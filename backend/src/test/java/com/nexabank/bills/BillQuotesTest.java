package com.nexabank.bills;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BillQuotesTest {

    /**
     * Values from saveNewBiller in src/app/features/bills/bills.ts, run in Node: consumer as
     * typed, then the stored form, the hash and the first bill.
     */
    @Test
    void aNewBillerGetsTheFirstBillTheAppWouldShow() {
        Object[][] golden = {
            {"electricity", "7704219983", "7704219983", 95237, "1680"},
            {"electricity", " ka-0042-bes ", "KA-0042-BES", 74513, "2590"},
            {"mobile", "98450 12345", "98450 12345", 34140, "510"},
            {"broadband", "act12345", "ACT12345", 67368, "990"},
            {"dth", "1029384756", "1029384756", 58582, "530"},
            {"gas", "6000193284", "6000193284", 31300, "740"},
            {"water", "RR-88812", "RR-88812", 73683, "740"},
            {"insurance", "482019374", "482019374", 46527, "15840"},
            {"fastag", "KA 01 AB 1234", "KA 01 AB 1234", 53573, "1360"},
            {"credit-card", "4417", "4417", 65325, "15190"},
            {"education", "dps2026x9", "DPS2026X9", 35875, "59130"},
            {"unknown", "ABC123", "ABC123", 17655, "1810"},
        };
        for (Object[] g : golden) {
            String category = (String) g[0];
            String consumer = (String) g[1];
            assertEquals(g[2], BillQuotes.normalizeConsumer(consumer));
            assertEquals(g[3], BillQuotes.seed(BillQuotes.normalizeConsumer(consumer)), consumer);
            assertEquals(new BigDecimal((String) g[4]).setScale(2), BillQuotes.firstBillAmount(category, consumer), consumer);
        }
    }

    /** For every hash ending, the amounts add up to the same total as the app's, category by category. */
    @Test
    void theAmountMathsMatchesTheAppForEveryHash() {
        Map<String, Long> appTotals = Map.ofEntries(
                Map.entry("electricity", 2548400L), Map.entry("mobile", 798800L), Map.entry("broadband", 1098800L),
                Map.entry("dth", 494300L), Map.entry("gas", 924550L), Map.entry("water", 624700L),
                Map.entry("insurance", 15340900L), Map.entry("fastag", 1249500L), Map.entry("credit-card", 21083200L),
                Map.entry("education", 41477000L));
        for (BillQuotes.Category c : BillQuotes.CATEGORIES) {
            long total = 0;
            for (int seed = 0; seed < 1000; seed++) {
                BigDecimal amount = BillQuotes.amount(c.low(), c.high(), seed);
                assertTrue(amount.compareTo(BigDecimal.valueOf(c.low() - 5)) >= 0
                        && amount.compareTo(BigDecimal.valueOf(c.high() + 5)) <= 0, c.id() + " " + amount);
                assertEquals(0, amount.remainder(BigDecimal.TEN).signum());
                total += amount.longValueExact();
            }
            assertEquals(appTotals.get(c.id()), total, c.id());
        }
        long fallback = 0;
        for (int seed = 0; seed < 1000; seed++) {
            fallback += BillQuotes.amount(500, 2500, seed).longValueExact();
        }
        assertEquals(1499000L, fallback);
    }

    @Test
    void theHashReadsCharactersLikeJavaScript() {
        assertEquals(87135, BillQuotes.seed("A😀B"));
        assertEquals("X", BillQuotes.normalizeConsumer(" x "));
        assertEquals("SS1", BillQuotes.normalizeConsumer("ß1"));
        assertEquals(90922, BillQuotes.seed("SS1"));
    }

    /** JavaScript: new Date(now + 10 days), then setHours(10, 0, 0, 0) in India time. */
    @Test
    void theFirstBillIsDueInTenDaysAtTenInTheMorning() {
        assertEquals(Instant.parse("2027-01-06T04:30:00Z"), BillQuotes.firstDueDate(Instant.parse("2026-12-27T10:30:15.123Z")));
        assertEquals(Instant.parse("2027-01-07T04:30:00Z"), BillQuotes.firstDueDate(Instant.parse("2026-12-27T18:45:00Z")));
        assertEquals(Instant.parse("2027-01-06T04:30:00Z"), BillQuotes.firstDueDate(Instant.parse("2026-12-27T18:29:59.999Z")));
        assertEquals(Instant.parse("2027-03-07T04:30:00Z"), BillQuotes.firstDueDate(Instant.parse("2027-02-25T06:00:00Z")));
    }

    @Test
    void consumerNumbersAreCheckedLikeTheApp() {
        assertProblem("Enter your consumer number.", "electricity", "  ");
        assertProblem("Enter your mobile number.", "mobile", "");
        assertProblem("Enter your last 4 digits of card.", "credit-card", null);
        assertProblem("Enter your consumer number.", "unknown", "");

        assertOk("mobile", "98450 12345");
        assertOk("mobile", "98450 12345");
        assertProblem("Enter a valid 10-digit mobile number.", "mobile", "58450 12345");
        assertProblem("Enter a valid 10-digit mobile number.", "mobile", "+91 98450 12345");

        assertOk("credit-card", "4417");
        assertProblem("Enter the last 4 digits of the card.", "credit-card", "441");
        assertProblem("Enter the last 4 digits of the card.", "credit-card", "44 17");

        assertOk("fastag", "KA 01 AB 1234");
        assertOk("fastag", "ka01ab1234");
        assertOk("fastag", "DL 3 C 0001");
        assertProblem("Enter a vehicle number like KA 01 AB 1234.", "fastag", "KA 01 AB 123");
        assertProblem("Enter a vehicle number like KA 01 AB 1234.", "fastag", "KA  01 AB 1234");

        assertOk("electricity", "7704219983");
        assertOk("water", "77 04 21");
        assertOk("gas", "ABC-DEF-1234");
        assertProblem("Use 6–16 letters or digits, as printed on your bill.", "electricity", "12345");
        assertProblem("Use 6–16 letters or digits, as printed on your bill.", "electricity", "ABCDEFGHIJKLMNOPQ");
        assertProblem("Use 6–16 letters or digits, as printed on your bill.", "broadband", "AB_123456");
    }

    @Test
    void providersComeFromTheList() {
        assertEquals(Optional.empty(), BillQuotes.providerProblem("electricity", "BESCOM"));
        assertEquals(Optional.empty(), BillQuotes.providerProblem("education", "BYJU’S"));
        assertEquals(Optional.empty(), BillQuotes.providerProblem("mobile", "Jio Postpaid"));
        assertEquals(Optional.empty(), BillQuotes.providerProblem("mobile", "Vi Prepaid"));
        assertEquals(Optional.of("Choose your provider."), BillQuotes.providerProblem("electricity", "Vi Prepaid"));
        assertEquals(Optional.of("Choose your provider."), BillQuotes.providerProblem("electricity", "Jio Postpaid"));
        assertEquals(Optional.of("Choose your provider."), BillQuotes.providerProblem("gas", null));
        assertEquals(Optional.of("Choose a bill category."), BillQuotes.providerProblem("rent", "Landlord"));
    }

    @Test
    void nicknames() {
        assertEquals(Optional.empty(), BillQuotes.nicknameProblem("x".repeat(24)));
        assertEquals(Optional.empty(), BillQuotes.nicknameProblem("  " + "x".repeat(24) + "  "));
        assertEquals(Optional.empty(), BillQuotes.nicknameProblem(null));
        assertEquals(Optional.of("Keep the nickname under 24 characters."), BillQuotes.nicknameProblem("x".repeat(25)));

        assertEquals("Electricity · BESCOM", BillQuotes.nicknameOrDefault("  ", "electricity", "BESCOM"));
        assertEquals("Piped Gas · Mahanagar Gas", BillQuotes.nicknameOrDefault(null, "gas", "Mahanagar Gas"));
        assertEquals("Home", BillQuotes.nicknameOrDefault(" Home ", "electricity", "BESCOM"));
    }

    @Test
    void theSameBillerIsSpottedWithOrWithoutSpaces() {
        assertTrue(BillQuotes.sameConsumer("90000 00000", "9000000000"));
        assertTrue(BillQuotes.sameConsumer("KA 01 AB 1234", "KA01AB1234"));
        assertFalse(BillQuotes.sameConsumer("KA01AB1234", "KA01AB1235"));
    }

    @Test
    void paymentsAreCheckedLikeTheApp() {
        BigDecimal due = new BigDecimal("2340.00");
        assertEquals(Optional.empty(), BillQuotes.paymentProblem("electricity", due, new BigDecimal("2340")));
        assertEquals(Optional.of("Pay the full amount due on this bill."),
                BillQuotes.paymentProblem("electricity", due, new BigDecimal("2000")));
        assertEquals(Optional.empty(), BillQuotes.paymentProblem("mobile", new BigDecimal("699"), new BigDecimal("500")));
        assertEquals(Optional.empty(), BillQuotes.paymentProblem("gas", BigDecimal.ZERO, new BigDecimal("750")));
        assertEquals(Optional.of("Bill payments are limited to ₹2,00,000 per transaction."),
                BillQuotes.paymentProblem("credit-card", due, new BigDecimal("200000.01")));
        assertEquals(Optional.of("Enter an amount greater than zero."), BillQuotes.paymentProblem("fastag", due, BigDecimal.ZERO));
        assertEquals(Optional.of("Amounts can have at most 2 decimal places."),
                BillQuotes.paymentProblem("fastag", due, new BigDecimal("1.005")));
        assertTrue(BillQuotes.isFlexible("water", BigDecimal.ZERO));
        assertFalse(BillQuotes.isFlexible("water", due));
    }

    @Test
    void prepaidRecharge() {
        assertEquals("Vi", BillQuotes.operatorFor("9845012345"));
        assertEquals("Jio", BillQuotes.operatorFor("9000000000"));
        assertEquals("Airtel", BillQuotes.operatorFor("7012345678"));
        assertEquals("Jio", BillQuotes.operatorFor("6123456789"));
        assertThrows(IllegalArgumentException.class, () -> BillQuotes.operatorFor("5123456789"));
        assertThrows(IllegalArgumentException.class, () -> BillQuotes.operatorFor("98450 12345"));

        assertEquals("Vi Prepaid", BillQuotes.prepaidProvider("Vi"));
        assertEquals("Prepaid 2345", BillQuotes.prepaidNickname("9845012345"));
        assertEquals("98450 12345", BillQuotes.prettyPhone("9845012345"));
        assertEquals("12345", BillQuotes.prettyPhone("12345"));

        assertEquals(List.of(199, 299, 719, 2999), BillQuotes.PLANS.stream().map(BillQuotes.Plan::price).toList());
        assertEquals("Popular", BillQuotes.plan(new BigDecimal("299.00")).orElseThrow().tag());
        assertEquals("365 days", BillQuotes.plan(new BigDecimal("2999")).orElseThrow().validity());
        assertTrue(BillQuotes.plan(new BigDecimal("300")).isEmpty());
    }

    /** The ids must be the ones the billers table accepts. */
    @Test
    void categoriesMatchTheSchema() {
        Set<String> ids = BillQuotes.CATEGORIES.stream().map(BillQuotes.Category::id).collect(Collectors.toSet());
        assertEquals(Set.of("electricity", "mobile", "broadband", "dth", "gas", "water", "insurance", "fastag",
                "credit-card", "education"), ids);
        assertEquals(ids, BillQuotes.PROVIDERS.keySet());
        assertTrue(BillQuotes.FLEXIBLE.stream().allMatch(ids::contains));
    }

    private static void assertProblem(String message, String category, String consumer) {
        assertEquals(Optional.of(message), BillQuotes.consumerProblem(category, consumer), category + " " + consumer);
    }

    private static void assertOk(String category, String consumer) {
        assertEquals(Optional.empty(), BillQuotes.consumerProblem(category, consumer), category + " " + consumer);
    }
}
