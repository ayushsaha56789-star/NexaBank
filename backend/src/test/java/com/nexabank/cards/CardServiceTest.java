package com.nexabank.cards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.cards.CardRules.Controls;
import com.nexabank.cards.CardService.CardUpdate;
import com.nexabank.cards.CardService.ControlsUpdate;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.security.CryptoService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class CardServiceTest {

    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    /** 30 Jun 2026, 20:00 in India but still the 30th in UTC: the new expiry is from the India date. */
    private static final Instant NOW = Instant.parse("2026-06-30T19:00:00Z");

    private final CardRepository repo = mock(CardRepository.class);
    private final CryptoService crypto = mock(CryptoService.class);
    private final AuditService audit = mock(AuditService.class);
    private final List<Object> published = new ArrayList<>();
    private final ApplicationEventPublisher events = published::add;
    private final CardService service = new CardService(repo, CardFixtures.PANS, crypto, audit, events,
            Clock.fixed(NOW, ZoneOffset.UTC), new Random(7));

    /** For a change that makes the card safer, or is refused first: the PIN must not be asked for. */
    private static final Runnable NO_STEP_UP = () -> {
        throw new AssertionError("this change needs no step-up");
    };

    private int stepUps;
    private final Runnable stepUp = () -> stepUps++;

    private Card credit;
    private Card virtual;

    @BeforeEach
    void cards() {
        Random r = new Random(1);
        credit = CardFixtures.card(USER, "credit", "NexaOne Metal", "visa", CardNumbers.newPan("visa", "4417", r), "AARAV SHARMA",
                "08/30", "obsidian", new BigDecimal("500000"), new BigDecimal("200000"), new Controls(true, false, true, false),
                null, NOW.minusSeconds(60));
        virtual = CardFixtures.card(USER, "virtual", "Shopping card", "rupay", CardNumbers.newPan("rupay", "1290", r), "AARAV SHARMA",
                "03/29", "mint", new BigDecimal("25000"), new BigDecimal("25000"), new Controls(true, false, false, false),
                null, NOW.minusSeconds(60));
        when(repo.lockByIdAndUserId(eq(credit.getId()), eq(USER))).thenReturn(Optional.of(credit));
        when(repo.lockByIdAndUserId(eq(virtual.getId()), eq(USER))).thenReturn(Optional.of(virtual));
        when(repo.findByIdAndUserId(eq(credit.getId()), eq(USER))).thenReturn(Optional.of(credit));
        when(repo.lockByIdAndUserId(anyString(), eq("usr_someoneelsexxxxxxxx"))).thenReturn(Optional.empty());
    }

    @Test
    void freezingSendsASecurityAlertAndIsAudited() {
        CardView v = service.update(USER, credit.getId(), new CardUpdate(true, null, null), NO_STEP_UP);
        assertTrue(v.frozen());
        assertEquals(NOW, credit.getUpdatedAt());
        verify(audit).record(eq(AuditActions.CARD_UPDATE), eq(AuditService.SUCCESS), eq(USER), contains("frozen"));
        CustomerAlert alert = (CustomerAlert) published.getFirst();
        assertEquals("security", alert.kind());
        assertEquals("Card ••4417 frozen", alert.title());
        assertEquals("/app/cards", alert.link());

        // Unfreezing needs the PIN, is audited and sends nothing.
        published.clear();
        service.update(USER, credit.getId(), new CardUpdate(false, null, null), stepUp);
        assertEquals(1, stepUps);
        assertFalse(credit.isFrozen());
        assertTrue(published.isEmpty());
    }

    @Test
    void theWholeCardCanBeSentBackUnchanged() {
        // The app sends every field; an unchanged daily limit isn't checked again and nothing is written.
        CardView v = service.update(USER, credit.getId(), new CardUpdate(false,
                new ControlsUpdate(true, false, true, false), new BigDecimal("200000.00")), NO_STEP_UP);
        assertFalse(v.frozen());
        assertEquals(NOW.minusSeconds(60), credit.getUpdatedAt());
        verifyNoInteractions(audit);
        assertTrue(published.isEmpty());
    }

    @Test
    void turningInternationalUseOnSendsAnAlert() {
        service.update(USER, credit.getId(), new CardUpdate(null, new ControlsUpdate(null, true, null, null), null), stepUp);
        assertEquals(1, stepUps);
        assertEquals(new Controls(true, true, true, false), credit.controls());
        assertEquals("International use turned on", ((CustomerAlert) published.getFirst()).title());
        assertEquals("Card ••4417 can now be used abroad.", ((CustomerAlert) published.getFirst()).body());
    }

    @Test
    void aNewDailyLimitMustBeOnTheSlider() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.update(USER, credit.getId(), new CardUpdate(null, null, new BigDecimal("7500")), NO_STEP_UP));
        assertEquals(400, e.status().value());
        assertEquals("Choose a daily limit in steps of ₹5,000.", e.getMessage());

        // Lowering it makes the card safer: no PIN.
        service.update(USER, credit.getId(), new CardUpdate(null, null, new BigDecimal("150000")), NO_STEP_UP);
        assertEquals(new BigDecimal("150000.00"), credit.getDailyLimit());
    }

    @Test
    void raisingTheLimitOrAnyChangeThatOpensTheCardUpNeedsTheStepUp() {
        service.update(USER, credit.getId(), new CardUpdate(null, null, new BigDecimal("300000")), stepUp);
        assertEquals(1, stepUps);
        assertEquals(new BigDecimal("300000.00"), credit.getDailyLimit());

        // Freezing while turning ATM use on: one switch opens the card up, so the PIN is asked for.
        service.update(USER, credit.getId(), new CardUpdate(true, new ControlsUpdate(null, null, null, true), null), stepUp);
        assertEquals(2, stepUps);

        // Turning switches off needs none.
        service.update(USER, credit.getId(), new CardUpdate(null, new ControlsUpdate(false, false, false, false), null),
                NO_STEP_UP);
        assertEquals(Controls.NONE, credit.controls());
    }

    @Test
    void aRefusedStepUpChangesNothing() {
        Runnable refuse = () -> {
            throw ApiException.forbidden("STEP_UP_REQUIRED", "Confirm with your MPIN to continue.");
        };
        ApiException e = assertThrows(ApiException.class, () -> service.update(USER, credit.getId(),
                new CardUpdate(null, new ControlsUpdate(null, true, null, null), new BigDecimal("400000")), refuse));
        assertEquals(403, e.status().value());
        assertFalse(credit.controls().international());
        assertEquals(new BigDecimal("200000.00"), credit.getDailyLimit());
        assertEquals(NOW.minusSeconds(60), credit.getUpdatedAt());
        verifyNoInteractions(audit);
        assertTrue(published.isEmpty());
    }

    @Test
    void aVirtualCardHasNoAtmUse() {
        ApiException e = assertThrows(ApiException.class, () -> service.update(USER, virtual.getId(),
                new CardUpdate(null, new ControlsUpdate(true, false, false, true), null), NO_STEP_UP));
        assertEquals("ATM withdrawals are not available on virtual cards.", e.getMessage());
        assertFalse(virtual.controls().atm());
    }

    @Test
    void anotherCustomersCardIsNotFound() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.update("usr_someoneelsexxxxxxxx", credit.getId(), new CardUpdate(true, null, null), NO_STEP_UP));
        assertEquals(404, e.status().value());
        assertEquals("Card not found.", e.getMessage());
        assertFalse(credit.isFrozen());
    }

    @Test
    void revealGivesTheNumberAndDerivedCvvButAuditsOnlyTheLastFour() {
        when(crypto.cvv(CardFixtures.pan(credit), "08/30")).thenReturn("123");
        CardSecretsView s = service.reveal(USER, credit.getId());
        assertEquals(CardFixtures.pan(credit), s.number());
        assertEquals("123", s.cvv());
        assertEquals("08/30", s.expiry());
        verify(audit).record(eq(AuditActions.CARD_REVEAL), eq(AuditService.SUCCESS), eq(USER),
                eq("card " + credit.getId() + " ••4417"));
        assertFalse(s.toString().contains(CardFixtures.pan(credit)));
    }

    @Test
    void blockingThenReplacing() {
        assertThrows(ApiException.class, () -> CardService.requireBlockReason("lost"));

        CardView blocked = service.block(USER, credit.getId(), "Stolen");
        assertEquals("blocked", blocked.status());
        assertEquals("Stolen", blocked.blockedReason());
        assertEquals(Controls.NONE, blocked.controls());
        CustomerAlert alert = (CustomerAlert) published.getLast();
        assertEquals("Card ••4417 blocked", alert.title());
        assertEquals("Reported as stolen. Replacement card dispatched to your address.", alert.body());

        // Blocked: nothing else changes, and it can't be blocked twice.
        ApiException frozen = assertThrows(ApiException.class,
                () -> service.update(USER, credit.getId(), new CardUpdate(false, null, null), NO_STEP_UP));
        assertEquals(422, frozen.status().value());
        assertEquals(422, assertThrows(ApiException.class, () -> service.block(USER, credit.getId(), "Lost")).status().value());
        assertEquals(422, assertThrows(ApiException.class, () -> service.reveal(USER, credit.getId())).status().value());

        String oldPan = CardFixtures.pan(credit);
        CardView fresh = service.replace(USER, credit.getId());
        assertEquals("active", fresh.status());
        assertNotEquals("4417", fresh.last4());
        assertNotEquals(oldPan, CardFixtures.pan(credit));
        assertTrue(CardNumbers.isLuhnValid(CardFixtures.pan(credit)));
        assertEquals("visa", CardNumbers.networkOf(CardFixtures.pan(credit)));
        assertEquals("07/31", fresh.expiry(), "issued on 1 Jul 2026 in India");
        assertEquals(CardRules.controlsAfterReplace("credit"), fresh.controls());
        assertEquals(CardView.MASKED_CVV, fresh.cvv());
        assertEquals("New card ••" + fresh.last4() + " activated", ((CustomerAlert) published.getLast()).title());
        assertEquals("It replaces card ••4417.", ((CustomerAlert) published.getLast()).body());
        verify(audit).record(eq(AuditActions.CARD_REPLACE), eq(AuditService.SUCCESS), eq(USER), contains("replaces ••4417"));

        // An active card isn't replaced.
        assertEquals(422, assertThrows(ApiException.class, () -> service.replace(USER, credit.getId())).status().value());
    }

    @Test
    void blockingAVirtualCardSuggestsANewOne() {
        service.block(USER, virtual.getId(), "Suspicious activity");
        assertEquals("Reported as suspicious activity. Issue a new virtual card any time.",
                ((CustomerAlert) published.getLast()).body());
        verify(audit, never()).record(eq(AuditActions.CARD_REVEAL), any(), any(), any());
    }
}
