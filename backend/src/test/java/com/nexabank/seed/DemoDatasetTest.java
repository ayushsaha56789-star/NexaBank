package com.nexabank.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class DemoDatasetTest {

    /** 27 Dec 2026, 16:00:15 in India. */
    private static final Instant NOW = Instant.parse("2026-12-27T10:30:15.123Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final DemoDataset demo = DemoDataset.create(CLOCK, "Aarav", "Sharma");

    @Test
    void theSameClockGivesTheSameData() {
        assertEquals(demo, DemoDataset.create(CLOCK, "Aarav", "Sharma"));
        // Only the instant matters, not the clock's zone: dates are always India time.
        assertEquals(demo, DemoDataset.create(Clock.fixed(NOW, ZoneId.of("America/New_York")), "Aarav", "Sharma"));
    }

    /**
     * The history is the frontend mock's. These values come from running
     * src/app/core/data/mock-data.ts at the same instant with TZ=Asia/Kolkata.
     */
    @Test
    void theHistoryMatchesTheFrontendMock() {
        List<SeedTransaction> txns = demo.transactions();
        assertEquals(235, txns.size());
        assertEquals(24, txns.stream().filter(t -> t.accountKey().equals("acc-sal")).count());
        assertEquals(new BigDecimal("648642.00"), total(txns, "debit"));
        assertEquals(new BigDecimal("1201060.00"), total(txns, "credit"));

        SeedTransaction newest = txns.getFirst();
        assertEquals("Amazon.in", newest.title());
        assertEquals("pending", newest.status());
        assertEquals("NX1252009497", newest.reference());
        assertEquals(Instant.ofEpochMilli(1798364895123L), newest.date());

        assertEquals("883344140911", txns.get(1).reference());
        assertEquals("Zepto", txns.get(1).title());
        assertEquals("NX6419910122", txns.get(2).reference());

        SeedTransaction failed = txns.stream().filter(t -> t.status().equals("failed")).findFirst().orElseThrow();
        assertEquals("IndiGo", failed.title());
        assertEquals("NX5393502771", failed.reference());

        SeedTransaction oldest = txns.getLast();
        assertEquals("Zentrix Technologies Pvt Ltd", oldest.title());
        assertEquals("Salary · July", oldest.subtitle());
        assertEquals("NEXAN78803673066", oldest.reference());
        assertEquals(Instant.parse("2026-07-01T03:30:00Z"), oldest.date());
    }

    @Test
    void theHistoryCoversSixMonthsAndEndsNow() {
        Set<YearMonth> months = demo.transactions().stream()
                .map(t -> YearMonth.from(t.date().atZone(DemoDataset.ZONE)))
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(Set.of(YearMonth.of(2026, 7), YearMonth.of(2026, 8), YearMonth.of(2026, 9),
                YearMonth.of(2026, 10), YearMonth.of(2026, 11), YearMonth.of(2026, 12)), months);
        assertNothingAfter(NOW, demo);
        assertNewestFirst(demo);
    }

    @Test
    void justAfterMidnightOnTheFirstNothingIsInTheFuture() {
        Instant now = LocalDate.of(2027, 3, 1).atTime(0, 5).atZone(DemoDataset.ZONE).toInstant();
        DemoDataset early = DemoDataset.create(Clock.fixed(now, ZoneOffset.UTC), "Aarav", "Sharma");
        assertNothingAfter(now, early);
        assertNewestFirst(early);
        assertTrue(early.transactions().size() > 150, "five full months of history");
    }

    @Test
    void moneyHasTwoDecimals() {
        Stream<BigDecimal> amounts = Stream.of(
                demo.transactions().stream().map(SeedTransaction::amount),
                demo.accounts().stream().map(SeedAccount::balance),
                demo.cards().stream().flatMap(c -> Stream.of(c.limit(), c.used(), c.dailyLimit())),
                demo.billers().stream().map(SeedBiller::amountDue),
                demo.goals().stream().flatMap(g -> Stream.of(g.target(), g.saved(), g.monthly())),
                demo.budgets().values().stream()).flatMap(s -> s);
        assertTrue(amounts.allMatch(a -> a.scale() == 2 && a.signum() >= 0));
        assertEquals(new BigDecimal("482350.75"), demo.accounts().getFirst().balance());
    }

    @Test
    void everyKeyPointsAtAnAccountInTheDataset() {
        Set<String> accounts = demo.accounts().stream().map(SeedAccount::key).collect(Collectors.toSet());
        assertEquals(Set.of("acc-sav", "acc-sal", "acc-fd"), accounts);
        assertTrue(demo.transactions().stream().allMatch(t -> accounts.contains(t.accountKey())));
        assertTrue(demo.cards().stream().map(SeedCard::linkedAccountKey)
                .allMatch(k -> k == null || accounts.contains(k)));
        assertEquals(1, demo.accounts().stream().filter(SeedAccount::primary).count());
    }

    @Test
    void aNewCustomerSeesTheDemoUnderTheirOwnName() {
        DemoDataset priya = DemoDataset.create(CLOCK, "  Priya ", "Nair Iyer");
        assertEquals("Priya", priya.profile().firstName());
        assertEquals("Nair Iyer", priya.profile().lastName());
        assertEquals("priya@nexa", priya.profile().upiHandle());
        assertTrue(priya.cards().stream().allMatch(c -> c.holder().equals("PRIYA NAIR IYER")));
        assertEquals(demo.transactions(), priya.transactions());
        assertNotEquals(demo.profile(), priya.profile());

        assertEquals("AARAV SHARMA", demo.cards().getFirst().holder());
        assertEquals("aarav@nexa", demo.profile().upiHandle());
    }

    @Test
    void theUpiIdKeepsOnlyLettersLikeTheMock() {
        assertEquals("annmarie@nexa", DemoDataset.upiHandle("Ann-Marie"));
        assertEquals("customer@nexa", DemoDataset.upiHandle("अर्जुन"));
        assertEquals("solo@nexa", DemoDataset.create(CLOCK, "Solo", null).profile().upiHandle());
        assertEquals("SOLO", DemoDataset.create(CLOCK, "Solo", null).cards().getFirst().holder());
    }

    @Test
    void theListsCannotBeChanged() {
        assertFalse(isMutable(demo.transactions()));
        assertFalse(isMutable(demo.cards()));
    }

    private static BigDecimal total(List<SeedTransaction> txns, String type) {
        return txns.stream().filter(t -> t.type().equals(type)).map(SeedTransaction::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void assertNothingAfter(Instant now, DemoDataset data) {
        assertTrue(data.transactions().stream().noneMatch(t -> t.date().isAfter(now)), "a transaction after now");
    }

    private static void assertNewestFirst(DemoDataset data) {
        List<SeedTransaction> txns = data.transactions();
        for (int i = 1; i < txns.size(); i++) {
            assertFalse(txns.get(i).date().isAfter(txns.get(i - 1).date()), "not newest first at " + i);
        }
    }

    private static boolean isMutable(List<?> list) {
        try {
            list.clear();
            return true;
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }
}
