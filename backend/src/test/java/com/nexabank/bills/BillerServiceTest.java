package com.nexabank.bills;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.bills.BillerService.BillerEdit;
import com.nexabank.bills.BillerService.NewBiller;
import com.nexabank.cards.Card;
import com.nexabank.cards.CardFixtures;
import com.nexabank.cards.CardNumbers;
import com.nexabank.cards.CardRepository;
import com.nexabank.cards.CardRules.Controls;
import com.nexabank.common.ApiException;
import com.nexabank.config.NexaProperties;
import com.nexabank.ledger.LedgerService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;

class BillerServiceTest {

    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    private static final Instant NOW = Instant.parse("2026-12-27T10:30:15.123Z");

    private final BillerRepository repo = mock(BillerRepository.class);
    private final CardRepository cards = mock(CardRepository.class);
    private final LedgerService ledger = mock(LedgerService.class);
    private final AuditService audit = mock(AuditService.class);
    private final BillerService service = new BillerService(repo, cards, ledger, props(), audit,
            Clock.fixed(NOW, ZoneOffset.UTC));

    /** The limits in application.yml: 5 new payees or billers in 24 hours. */
    private static NexaProperties props() {
        NexaProperties.Limits limits = new NexaProperties.Limits(new BigDecimal("500000"), new BigDecimal("10000000"),
                new BigDecimal("200000"), new BigDecimal("10000000"), new BigDecimal("100000"), new BigDecimal("100000"),
                Duration.ofHours(24), new BigDecimal("50000"), 5, new BigDecimal("10000000"), Duration.ofHours(24),
                new BigDecimal("5000"), new BigDecimal("200000"), new BigDecimal("500000"));
        NexaProperties props = mock(NexaProperties.class);
        when(props.limits()).thenReturn(limits);
        return props;
    }

    @BeforeEach
    void stubs() {
        when(repo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(repo.findByUserIdAndCategoryAndProvider(anyString(), anyString(), anyString())).thenReturn(List.of());
        when(cards.lockCreditCardsEndingIn(anyString(), anyString())).thenReturn(List.of());
    }

    @Test
    void aNewBillerGetsTheServersFirstBill() {
        BillerView v = service.add(USER, new NewBiller("broadband", "ACT Fibernet", " act12345 ", "  ", null));
        assertEquals("ACT12345", v.consumerNumber());
        assertEquals("Broadband · ACT Fibernet", v.nickname());
        assertEquals(new BigDecimal("990.00"), v.amountDue());
        assertEquals(Instant.parse("2027-01-06T04:30:00Z"), v.dueDate());
        assertEquals("due", v.status());
        assertFalse(v.autopay());
        assertTrue(v.id().startsWith("bil_"));
        verify(audit).record(eq(AuditActions.BILLER_ADD), eq(AuditService.SUCCESS), eq(USER), any());
    }

    @Test
    void theFormsChecksAreRepeated() {
        assertField("category", "Choose a bill category.", new NewBiller("rent", "Landlord", "123456", null, false));
        assertField("provider", "Choose your provider.", new NewBiller("electricity", "Jio Postpaid", "7704219983", null, false));
        assertField("consumerNumber", "Enter a valid 10-digit mobile number.", new NewBiller("mobile", "Jio Postpaid", "58450 12345", null, false));
        assertField("nickname", "Keep the nickname under 24 characters.",
                new NewBiller("electricity", "BESCOM", "7704219983", "x".repeat(25), false));
        assertField("category", "Choose a bill category.", null);
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void theSameBillerIsNotSavedTwice() {
        Biller jio = new Biller(USER, "mobile", "Jio Postpaid", "90000 00000", "My Jio", new BigDecimal("699"), NOW, "due", false, NOW);
        when(repo.findByUserIdAndCategoryAndProvider(USER, "mobile", "Jio Postpaid")).thenReturn(List.of(jio));
        ApiException e = assertThrows(ApiException.class,
                () -> service.add(USER, new NewBiller("mobile", "Jio Postpaid", "9000000000", null, false)));
        assertEquals(409, e.status().value());
        assertEquals("This biller is already saved.", e.getMessage());

        // A race with another tab ends the same way.
        when(repo.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_billers_consumer"));
        assertEquals(409, assertThrows(ApiException.class,
                () -> service.add(USER, new NewBiller("electricity", "BESCOM", "7704219983", null, false))).status().value());
    }

    @Test
    void thereIsACap() {
        when(repo.countByUserId(USER)).thenReturn((long) BillerService.MAX_BILLERS);
        ApiException e = assertThrows(ApiException.class,
                () -> service.add(USER, new NewBiller("electricity", "BESCOM", "7704219983", null, false)));
        assertEquals(422, e.status().value());
    }

    @Test
    void onlyAFewBillersCanBeAddedInADay() {
        when(repo.countAddedSince(USER, NOW.minus(Duration.ofHours(24)))).thenReturn(5L);
        ApiException e = assertThrows(ApiException.class,
                () -> service.add(USER, new NewBiller("electricity", "BESCOM", "7704219983", null, false)));
        assertEquals(422, e.status().value());
        assertEquals("BILLER_LIMIT", e.code());
        assertEquals("You can add up to 5 billers in 24 hours. Try again later.", e.getMessage());
        verify(repo, never()).saveAndFlush(any());
        // The customer row is locked before anything is counted, so two tabs can't both get the fifth.
        InOrder order = inOrder(ledger, repo);
        order.verify(ledger).lockCustomer(USER);
        order.verify(repo).countAddedSince(eq(USER), any());

        // The customer's own card is not someone new to pay.
        Card card = CardFixtures.card(USER, "credit", "NexaOne Metal", "visa", CardNumbers.newPan("visa", "4417", new Random(3)),
                "AARAV SHARMA", "08/30", "obsidian", new BigDecimal("500000"), new BigDecimal("200000"), Controls.NONE, null, NOW);
        when(cards.lockCreditCardsEndingIn(USER, "4417")).thenReturn(List.of(card));
        assertEquals("credit-card", service.add(USER, new NewBiller("credit-card", "NexaOne Metal", "4417", null, false)).category());
    }

    @Test
    void aBillerForTheCustomersOwnCardShowsThatCardsBill() {
        Card card = CardFixtures.card(USER, "credit", "NexaOne Metal", "visa", CardNumbers.newPan("visa", "4417", new Random(3)),
                "AARAV SHARMA", "08/30", "obsidian", new BigDecimal("500000"), new BigDecimal("200000"), Controls.NONE, null, NOW);
        when(cards.lockCreditCardsEndingIn(USER, "4417")).thenReturn(List.of(card));
        BillerView v = service.add(USER, new NewBiller("credit-card", "NexaOne Metal", "4417", null, true));
        // Nothing spent on the card yet, so nothing is due.
        assertEquals(new BigDecimal("0.00"), v.amountDue());
        assertEquals("paid", v.status());
        assertTrue(v.autopay());

        // Another bank's card gets the usual first bill.
        BillerView other = service.add(USER, new NewBiller("credit-card", "Other bank card", "9911", null, false));
        assertEquals("due", other.status());
        assertTrue(other.amountDue().signum() > 0);
    }

    @Test
    void editingKeepsWhatIsLeftOut() {
        Biller b = new Biller(USER, "electricity", "BESCOM", "7704219983", "A nickname from the old form, long",
                new BigDecimal("2340"), NOW, "due", false, NOW.minusSeconds(5));
        when(repo.lockByIdAndUserId(b.getId(), USER)).thenReturn(Optional.of(b));

        // The AutoPay switch sends the stored nickname back, even one longer than the form allows now.
        BillerView v = service.edit(USER, b.getId(), new BillerEdit(b.getNickname(), true));
        assertTrue(v.autopay());
        assertEquals("A nickname from the old form, long", v.nickname());

        assertEquals("Keep the nickname under 24 characters.", assertThrows(ApiException.class,
                () -> service.edit(USER, b.getId(), new BillerEdit("y".repeat(25), null))).getMessage());

        assertEquals("Electricity · BESCOM", service.edit(USER, b.getId(), new BillerEdit(" ", null)).nickname());
        assertTrue(b.isAutopay());

        when(repo.lockByIdAndUserId(b.getId(), "usr_someoneelsexxxxxxxx")).thenReturn(Optional.empty());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.edit("usr_someoneelsexxxxxxxx", b.getId(), new BillerEdit(null, false))).status().value());
    }

    @Test
    void anEditThatChangesNothingWritesNothing() {
        Biller b = new Biller(USER, "water", "BWSSB", "RR-88812", "Water", new BigDecimal("740"), NOW, "due", true, NOW);
        when(repo.lockByIdAndUserId(b.getId(), USER)).thenReturn(Optional.of(b));
        service.edit(USER, b.getId(), new BillerEdit("Water", true));
        service.edit(USER, b.getId(), null);
        verifyNoInteractions(audit);
    }

    private void assertField(String field, String message, NewBiller body) {
        ApiException e = assertThrows(ApiException.class, () -> service.add(USER, body));
        assertEquals(400, e.status().value());
        assertEquals(message, e.getMessage(), field);
    }
}
