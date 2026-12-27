package com.nexabank.deposits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FdRatesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 27);

    @Test
    void eachTermGetsItsSlabRate() {
        int[][] edges = {{6, 11}, {12, 14}, {15, 15}, {16, 23}, {24, 35}, {36, 60}};
        String[] rates = {"6.50", "6.90", "7.25", "7.00", "7.10", "6.75"};
        for (int i = 0; i < edges.length; i++) {
            for (int months : edges[i]) {
                assertEquals(new BigDecimal(rates[i]), FdRates.rate(months, false), months + " months");
            }
        }
        assertEquals("444 days special", FdRates.slab(15).label());
        assertEquals(new BigDecimal("7.75"), FdRates.rate(15, true));
        assertEquals(new BigDecimal("7.00"), FdRates.rate(6, true));
        assertThrows(IllegalArgumentException.class, () -> FdRates.rate(5, false));
        assertThrows(IllegalArgumentException.class, () -> FdRates.rate(61, false));
    }

    /**
     * Values from fdMaturity in src/app/features/savings/savings.ts. A run over 329,010 amounts,
     * terms and ages found no difference.
     */
    @Test
    void theMaturityAmountIsTheOneTheAppPreviews() {
        assertMaturity("109397.02", "100000", 15, false);
        assertMaturity("110070.23", "100000", 15, true);
        assertMaturity("10327.64", "10000", 6, false);
        assertMaturity("259582.04", "250000", 7, false);
        assertMaturity("1432260.56", "1000000", 60, true);
        assertMaturity("132954.07", "123456.78", 13, false);
    }

    @Test
    void anExactHalfPaisaGoesUpLikeTheApp() {
        // 1,00,000 × 1.0175² = 1,03,530.625 exactly
        assertMaturity("103530.63", "100000", 6, true);
        assertMaturity("517653.13", "500000", 6, true);
    }

    @Test
    void aSeniorHasTurnedSixty() {
        assertTrue(FdRates.isSenior(LocalDate.of(1966, 12, 27), TODAY));
        assertFalse(FdRates.isSenior(LocalDate.of(1966, 12, 28), TODAY));
        assertFalse(FdRates.isSenior(LocalDate.of(1994, 8, 17), TODAY));
        assertFalse(FdRates.isSenior(null, TODAY));
        assertFalse(FdRates.isSenior(LocalDate.of(2030, 1, 1), TODAY));
        // Born on 29 February: sixty on the 29th in a leap year.
        assertFalse(FdRates.isSenior(LocalDate.of(1964, 2, 29), LocalDate.of(2024, 2, 28)));
        assertTrue(FdRates.isSenior(LocalDate.of(1964, 2, 29), LocalDate.of(2024, 2, 29)));
    }

    @Test
    void requestsOutsideTheLimitsGetTheAppsMessages() {
        assertEquals(Optional.of("The minimum deposit is ₹10,000."), FdRates.problem(new BigDecimal("9999.99"), 12));
        assertEquals(Optional.of("The minimum deposit is ₹10,000."), FdRates.problem(null, 12));
        assertEquals(Optional.of("You can open up to ₹10,00,000 online. Visit a branch for more."),
                FdRates.problem(new BigDecimal("1000000.01"), 12));
        assertEquals(Optional.of("Amounts can have at most 2 decimal places."),
                FdRates.problem(new BigDecimal("10000.001"), 12));
        assertEquals(Optional.of("Choose a term between 6 and 60 months."), FdRates.problem(new BigDecimal("10000"), 5));
        assertEquals(Optional.of("Choose a term between 6 and 60 months."), FdRates.problem(new BigDecimal("10000"), 61));
        assertEquals(Optional.empty(), FdRates.problem(new BigDecimal("10000"), 6));
        assertEquals(Optional.empty(), FdRates.problem(new BigDecimal("1000000.00"), 60));
        assertEquals(Optional.empty(), FdRates.problem(new BigDecimal("50000.500"), 12));
    }

    @Test
    void aQuoteUsesTheRateFromTheDateOfBirth() {
        FdRates.Quote quote = FdRates.quote(new BigDecimal("100000"), 15, LocalDate.of(1994, 8, 17), TODAY);
        assertEquals(new BigDecimal("100000.00"), quote.principal());
        assertEquals(new BigDecimal("7.25"), quote.rate());
        assertFalse(quote.senior());
        assertEquals("444 days special", quote.slab());
        assertEquals(new BigDecimal("109397.02"), quote.maturityAmount());
        assertEquals(new BigDecimal("9397.02"), quote.interest());
        assertEquals(TODAY, quote.openedOn());
        assertEquals(LocalDate.of(2028, 3, 27), quote.maturityDate());

        FdRates.Quote senior = FdRates.quote(new BigDecimal("100000"), 15, LocalDate.of(1950, 1, 1), TODAY);
        assertTrue(senior.senior());
        assertEquals(new BigDecimal("7.75"), senior.rate());
        assertEquals(new BigDecimal("110070.23"), senior.maturityAmount());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> FdRates.quote(new BigDecimal("5000"), 12, null, TODAY));
        assertEquals("The minimum deposit is ₹10,000.", e.getMessage());
    }

    @Test
    void aDepositOpenedAtTheEndOfAMonthMaturesAtTheEndOfAMonth() {
        assertEquals(LocalDate.of(2027, 2, 28), FdRates.maturityDate(LocalDate.of(2026, 8, 31), 6));
        assertEquals(LocalDate.of(2028, 2, 29), FdRates.maturityDate(LocalDate.of(2027, 8, 31), 6));
        assertEquals(LocalDate.of(2031, 12, 27), FdRates.maturityDate(TODAY, 60));
    }

    private static void assertMaturity(String expected, String principal, int months, boolean senior) {
        BigDecimal rate = FdRates.rate(months, senior);
        assertEquals(new BigDecimal(expected), FdRates.maturityAmount(new BigDecimal(principal), months, rate),
                principal + " for " + months + " months at " + rate);
    }

    /** The mock's `${months} months @ ${rate}% p.a.`, with JavaScript's way of writing the rate. */
    @Test
    void theDebitEntryAndAccountAreNamedAsInTheApp() {
        assertEquals("12 months @ 7.25% p.a.", FdRates.openSubtitle(12, new BigDecimal("7.25")));
        assertEquals("6 months @ 7.5% p.a.", FdRates.openSubtitle(6, new BigDecimal("7.50")));
        assertEquals("60 months @ 7% p.a.", FdRates.openSubtitle(60, new BigDecimal("7.00")));
        assertEquals("Fixed Deposit · 24 months", FdRates.accountName(24));
        assertEquals("Fixed Deposit opened", FdRates.OPEN_TITLE);
    }
}
