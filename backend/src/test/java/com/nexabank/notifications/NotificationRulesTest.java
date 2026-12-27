package com.nexabank.notifications;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class NotificationRulesTest {

    @Test
    void textIsShortenedToWhatTheColumnHolds() {
        assertEquals("Card frozen", NotificationRules.fit("  Card frozen  ", 100));
        assertEquals("", NotificationRules.fit(null, 100));
        assertEquals("x".repeat(100), NotificationRules.fit("x".repeat(100), 100));
        String cut = NotificationRules.fit("x".repeat(101), 100);
        assertEquals("x".repeat(99) + "…", cut);
        assertEquals(100, cut.codePointCount(0, cut.length()));
        // An emoji is one character to MySQL and is never split in half.
        String emoji = NotificationRules.fit("😀".repeat(5), 3);
        assertEquals("😀😀…", emoji);
        assertEquals("ab…", NotificationRules.fit("ab   cdef", 4));
        assertThrows(IllegalArgumentException.class, () -> NotificationRules.fit("x", 0));
    }

    @Test
    void linksStayInsideTheApp() {
        assertTrue(NotificationRules.isValidLink("/app"));
        assertTrue(NotificationRules.isValidLink("/app/bills"));
        assertTrue(NotificationRules.isValidLink("/app/savings?goal=gol_k3v9q0abcdefghjkmnpq"));
        assertTrue(NotificationRules.isValidLink("/app/settings?section=security"));
        assertFalse(NotificationRules.isValidLink(null));
        assertFalse(NotificationRules.isValidLink("https://example.com/app"));
        assertFalse(NotificationRules.isValidLink("//example.com"));
        assertFalse(NotificationRules.isValidLink("javascript:alert(1)"));
        assertFalse(NotificationRules.isValidLink("/application"));
        assertFalse(NotificationRules.isValidLink("/app/bills\"><script>"));
        assertFalse(NotificationRules.isValidLink("/app/" + "x".repeat(100)));
    }

    @Test
    void theAppMayOnlyPostInfoRemindersAndOffers() {
        assertEquals(Optional.empty(), NotificationRules.clientKindProblem("info"));
        assertEquals(Optional.empty(), NotificationRules.clientKindProblem("reminder"));
        assertEquals(Optional.empty(), NotificationRules.clientKindProblem("offer"));
        for (String kind : new String[] {"credit", "debit", "security"}) {
            assertEquals(Optional.of("Only the bank can send this kind of notification."),
                    NotificationRules.clientKindProblem(kind), kind);
        }
        assertEquals(Optional.of("Choose a notification kind."), NotificationRules.clientKindProblem("alert"));
        assertEquals(Optional.of("Choose a notification kind."), NotificationRules.clientKindProblem(null));
        assertTrue(NotificationRules.KINDS.containsAll(NotificationRules.CLIENT_KINDS));
    }
}
