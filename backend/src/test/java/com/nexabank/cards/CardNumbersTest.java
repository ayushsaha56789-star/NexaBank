package com.nexabank.cards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class CardNumbersTest {

    private static final byte[] KEY = "nexabank-test-cvv-key-0123456789".getBytes(StandardCharsets.UTF_8);

    @Test
    void theLuhnCheckAgreesWithKnownNumbers() {
        assertTrue(CardNumbers.isLuhnValid("4111111111111111"));
        assertTrue(CardNumbers.isLuhnValid("79927398713"));
        assertTrue(CardNumbers.isLuhnValid("5555555555554444"));
        assertFalse(CardNumbers.isLuhnValid("4111111111111112"));
        assertFalse(CardNumbers.isLuhnValid("4111-1111-1111-1111"));
        assertFalse(CardNumbers.isLuhnValid(""));
        assertFalse(CardNumbers.isLuhnValid(null));
    }

    @Test
    void aNewNumberHasTheNetworksPrefixTheLastFourAndPassesLuhn() {
        SplittableRandom random = new SplittableRandom(48213907);
        Map<String, String> demo = Map.of("visa", "4417", "rupay", "8023", "mastercard", "1290");
        Set<String> prefixes = new HashSet<>();
        for (int i = 0; i < 3000; i++) {
            for (Map.Entry<String, String> card : demo.entrySet()) {
                String pan = CardNumbers.newPan(card.getKey(), card.getValue(), random);
                assertEquals(16, pan.length(), pan);
                assertTrue(CardNumbers.isLuhnValid(pan), pan);
                assertTrue(pan.endsWith(card.getValue()), pan);
                assertEquals(card.getValue(), CardNumbers.last4(pan));
                assertEquals(card.getKey(), CardNumbers.networkOf(pan), pan);
                prefixes.add(pan.substring(0, card.getKey().equals("visa") ? 1 : 2));
            }
        }
        assertEquals(Set.of("4", "51", "52", "53", "54", "55", "60", "65"), prefixes);
    }

    @Test
    void numbersAreRandom() {
        SplittableRandom random = new SplittableRandom(7);
        Set<String> pans = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String pan = CardNumbers.newPan("visa", random);
            assertTrue(CardNumbers.isLuhnValid(pan));
            int last4 = Integer.parseInt(CardNumbers.last4(pan));
            assertTrue(last4 >= 1000 && last4 <= 9999, pan);
            pans.add(pan);
        }
        assertEquals(1000, pans.size());
    }

    @Test
    void aReplacementNeverKeepsTheOldLastFour() {
        SplittableRandom random = new SplittableRandom(1);
        for (int i = 0; i < 20000; i++) {
            String last4 = CardNumbers.newLast4(random, "4417");
            assertNotEquals("4417", last4);
            assertTrue(last4.matches("[1-9]\\d{3}"), last4);
        }
    }

    @Test
    void badInputIsRefused() {
        SplittableRandom random = new SplittableRandom(1);
        assertThrows(IllegalArgumentException.class, () -> CardNumbers.newPan("amex", "1234", random));
        assertThrows(IllegalArgumentException.class, () -> CardNumbers.newPan(null, "1234", random));
        assertThrows(IllegalArgumentException.class, () -> CardNumbers.newPan("visa", "123", random));
        assertThrows(IllegalArgumentException.class, () -> CardNumbers.newPan("visa", "12a4", random));
        assertThrows(IllegalArgumentException.class, () -> CardNumbers.networkOf("3782822463100005"));
    }

    @Test
    void aCardIsValidForFiveYearsFromTheMonthItIsIssued() {
        assertEquals("12/31", CardNumbers.expiry(LocalDate.of(2026, 12, 27)));
        assertEquals("01/32", CardNumbers.expiry(LocalDate.of(2027, 1, 5)));
        assertEquals("02/33", CardNumbers.expiry(LocalDate.of(2028, 2, 29)));
        assertEquals("03/00", CardNumbers.expiry(LocalDate.of(2095, 3, 1)));
    }

    /** Values from Node: createHmac('sha256', key).update(`${pan}|${expiry}`).digest().readUInt32BE(0) % 1000. */
    @Test
    void theCvvIsDerivedFromTheNumberAndExpiry() {
        assertEquals("849", CardNumbers.cvv(KEY, "4417123412344417", "08/30"));
        assertEquals("834", CardNumbers.cvv(KEY, "6521000000008023", "11/29"));
        assertEquals("349", CardNumbers.cvv(KEY, "5312345678901290", "12/31"));
        assertEquals(CardNumbers.cvv(KEY, "4417123412344417", "08/30"), CardNumbers.cvv(KEY.clone(), "4417123412344417", "08/30"));
        byte[] otherKey = "another-key-another-key-00000000".getBytes(StandardCharsets.UTF_8);
        assertNotEquals(CardNumbers.cvv(KEY, "4417123412344417", "08/30"), CardNumbers.cvv(otherKey, "4417123412344417", "08/30"));
        assertThrows(IllegalArgumentException.class, () -> CardNumbers.cvv(new byte[0], "4417123412344417", "08/30"));
        assertThrows(IllegalArgumentException.class, () -> CardNumbers.cvv(null, "4417123412344417", "08/30"));
    }

    @Test
    void cvvsAreThreeDigitsAndSpreadOut() {
        SplittableRandom random = new SplittableRandom(99);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 5000; i++) {
            String cvv = CardNumbers.cvv(KEY, CardNumbers.newPan("rupay", random), "12/31");
            assertTrue(cvv.matches("\\d{3}"), cvv);
            seen.add(cvv);
        }
        // 5,000 draws from 1,000 values leave about 7 unseen.
        assertTrue(seen.size() > 950, "nearly every CVV turns up: " + seen.size());
    }
}
