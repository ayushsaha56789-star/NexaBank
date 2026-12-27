package com.nexabank.cards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.bills.Biller;
import com.nexabank.bills.BillerRepository;
import com.nexabank.cards.CardPaymentService.CardPaid;
import com.nexabank.cards.CardPaymentService.PayRequest;
import com.nexabank.cards.CardPaymentService.Redeemed;
import com.nexabank.cards.CardRules.Controls;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import com.nexabank.ledger.Account;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerEntry;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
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
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

class CardPaymentServiceTest {

    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    private static final String FROM = "acc_salaryxxxxxxxxxxxxx";
    private static final Instant NOW = Instant.parse("2026-12-27T10:30:15.123Z");
    private static final Instant CARD_DUE = Instant.parse("2027-01-05T04:30:00Z");

    private final LedgerService ledger = mock(LedgerService.class);
    private final CardRepository cards = mock(CardRepository.class);
    private final BillerRepository billers = mock(BillerRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final List<Object> published = new ArrayList<>();
    private final ApplicationEventPublisher events = published::add;
    private final CardPaymentService service = new CardPaymentService(ledger, cards, billers, audit, events,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final ArgumentCaptor<Posting> posting = ArgumentCaptor.forClass(Posting.class);

    private Card card;

    @BeforeEach
    void stubs() {
        LedgerEntry entry = mock(LedgerEntry.class);
        when(entry.getId()).thenReturn("txn_bbbbbbbbbbbbbbbbbbbb");
        when(entry.getReference()).thenReturn("UPI6301234567");
        Account account = mock(Account.class);
        when(account.masked()).thenReturn("••4021");
        when(ledger.debit(posting.capture())).thenReturn(new Posted(entry, account));
        when(billers.findByUserIdAndCategoryAndConsumerNumber(anyString(), anyString(), anyString())).thenReturn(List.of());
        when(billers.save(any())).thenAnswer(inv -> inv.getArgument(0));

        card = CardFixtures.creditCard(USER, new BigDecimal("42000"), new BigDecimal("2100"), 1999, CARD_DUE, NOW);
        lockable(card);
    }

    private void lockable(Card c) {
        when(cards.lockByIdAndUserId(c.getId(), USER)).thenReturn(Optional.of(c));
    }

    private Biller savedBiller(String provider, String nickname) {
        Biller b = new Biller(USER, "credit-card", provider, "4417", nickname, new BigDecimal("42000"), CARD_DUE, "due",
                true, NOW.minusSeconds(86_400));
        when(billers.findByUserIdAndCategoryAndConsumerNumber(USER, "credit-card", "4417")).thenReturn(List.of(b));
        when(billers.lockByIdAndUserId(b.getId(), USER)).thenReturn(Optional.of(b));
        return b;
    }

    @Test
    void aPaymentLowersWhatIsOwedAndMakesTheCardsBiller() {
        CardPaid paid = service.pay(USER, card.getId(), new PayRequest(new BigDecimal("5000.00"), FROM));

        Posting p = posting.getValue();
        assertEquals(EntryKind.CARD_PAYMENT, p.kind());
        assertEquals(FROM, p.accountId());
        assertEquals("NexaOne Metal", p.title());
        assertEquals("NexaOne Metal ••4417 · Bill payment", p.subtitle());
        assertEquals("bills", p.category());
        assertEquals("UPI", p.mode());
        assertEquals(card.getId(), p.relatedId());

        assertEquals(new BigDecimal("37000.00"), card.getUsed());
        assertEquals(Money.ZERO, card.getMinDue());
        assertEquals(new BigDecimal("37000.00"), paid.card().used());

        ArgumentCaptor<Biller> made = ArgumentCaptor.forClass(Biller.class);
        verify(billers).save(made.capture());
        Biller b = made.getValue();
        assertEquals("credit-card", b.getCategory());
        assertEquals("NexaOne Metal", b.getProvider());
        assertEquals("4417", b.getConsumerNumber());
        assertEquals("NexaOne Metal ••4417", b.getNickname());
        assertEquals(new BigDecimal("37000.00"), b.getAmountDue());
        assertEquals("due", b.getStatus());
        assertEquals(CARD_DUE, b.getDueDate());
        assertEquals(b.getId(), paid.biller().id());

        CustomerAlert alert = (CustomerAlert) published.getFirst();
        assertEquals("debit", alert.kind());
        assertEquals("NexaOne Metal bill paid", alert.title());
        assertEquals(Money.format(new BigDecimal("5000")) + " · Ref UPI6301234567", alert.body());
        assertEquals("/app/cards", alert.link());
        verify(audit).record(eq(AuditActions.CARD_PAYMENT), eq(AuditService.SUCCESS), eq(USER), contains("••4417"));

        InOrder order = inOrder(ledger, cards);
        order.verify(ledger).lockCustomer(USER);
        order.verify(cards).lockByIdAndUserId(card.getId(), USER);
        order.verify(ledger).debit(any());
    }

    @Test
    void theCardsSavedBillerFollowsTheCard() {
        Biller b = savedBiller("NexaOne Metal", "My metal card");
        CardPaid paid = service.pay(USER, card.getId(), new PayRequest(new BigDecimal("42000.00"), FROM));

        assertEquals("My metal card · Bill payment", posting.getValue().subtitle());
        assertEquals(Money.ZERO, b.getAmountDue());
        assertEquals("paid", b.getStatus());
        assertEquals(b.getId(), paid.biller().id());
        verify(billers, never()).save(any());
    }

    @Test
    void anotherBanksCardIsNotTheCardsBiller() {
        savedBiller("Other bank card", "Spouse's card");
        service.pay(USER, card.getId(), new PayRequest(new BigDecimal("1000.00"), FROM));
        assertEquals("NexaOne Metal ••4417 · Bill payment", posting.getValue().subtitle());
        verify(billers).save(any());
    }

    @Test
    void noBillerIsMadePastTheBillsPagesCap() {
        when(billers.countByUserId(USER)).thenReturn((long) CardPaymentService.MAX_BILLERS);
        CardPaid paid = service.pay(USER, card.getId(), new PayRequest(new BigDecimal("1000.00"), FROM));
        assertNull(paid.biller());
        assertEquals(new BigDecimal("41000.00"), card.getUsed());
        verify(billers, never()).save(any());
    }

    @Test
    void aBlockedCardsBillCanStillBePaid() {
        card.block("Lost", NOW.minusSeconds(60));
        service.pay(USER, card.getId(), new PayRequest(new BigDecimal("1000.00"), FROM));
        assertEquals(new BigDecimal("41000.00"), card.getUsed());
    }

    @Test
    void onlyWhatIsOwedOnACreditCardCanBePaid() {
        ApiException over = assertThrows(ApiException.class,
                () -> service.pay(USER, card.getId(), new PayRequest(new BigDecimal("42000.01"), FROM)));
        assertEquals(422, over.status().value());
        assertEquals("CARD_AMOUNT", over.code());
        assertEquals("You only owe " + Money.format(new BigDecimal("42000")) + ".", over.getMessage());

        Card debit = CardFixtures.card(USER, "debit", "Classic debit", "rupay", CardNumbers.newPan("rupay", "8812", new Random(2)),
                "AARAV SHARMA", "11/29", "ocean", new BigDecimal("100000"), new BigDecimal("50000"),
                new Controls(true, false, true, true), FROM, NOW);
        lockable(debit);
        ApiException notCredit = assertThrows(ApiException.class,
                () -> service.pay(USER, debit.getId(), new PayRequest(new BigDecimal("100.00"), FROM)));
        assertEquals("Only a credit card has a bill to pay.", notCredit.getMessage());

        when(cards.lockByIdAndUserId("crd_someoneelsesxxxxxxx", USER)).thenReturn(Optional.empty());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.pay(USER, "crd_someoneelsesxxxxxxx", new PayRequest(BigDecimal.TEN, FROM))).status().value());
        verify(ledger, never()).debit(any());
    }

    @Test
    void thePayRequestIsCheckedFirst() {
        PayRequest ok = service.validate(new PayRequest(new BigDecimal("99.9"), FROM + " "));
        assertEquals(new BigDecimal("99.90"), ok.amount());
        assertEquals(FROM, ok.fromAccountId());
        ApiException noAmount = assertThrows(ApiException.class, () -> service.validate(null));
        assertTrue(noAmount.fields().containsKey("amount"));
        ApiException noAccount = assertThrows(ApiException.class,
                () -> service.validate(new PayRequest(BigDecimal.TEN, null)));
        assertTrue(noAccount.fields().containsKey("fromAccountId"));
    }

    @Test
    void redeemingTurnsEveryPointIntoStatementCredit() {
        Biller b = savedBiller("NexaOne Metal", "NexaOne Metal ••4417");
        Redeemed r = service.redeem(USER, card.getId());

        // 1,999 points at ₹0.25 is ₹499.75, rounded down to ₹499.
        assertEquals(1999, r.points());
        assertEquals(new BigDecimal("499.00"), r.value());
        assertEquals(0, card.getRewardPoints());
        assertEquals(new BigDecimal("41501.00"), card.getUsed());
        assertEquals(new BigDecimal("41501.00"), b.getAmountDue());
        assertNotNull(r.biller());
        verify(ledger, never()).debit(any());
        verify(ledger, never()).credit(any());

        CustomerAlert alert = (CustomerAlert) published.getFirst();
        assertEquals("credit", alert.kind());
        assertEquals("Reward points redeemed", alert.title());
        verify(audit).record(eq(AuditActions.CARD_REDEEM), eq(AuditService.SUCCESS), eq(USER), contains("1999 points"));
    }

    @Test
    void redeemingWithoutABillerLeavesBillersAlone() {
        Redeemed r = service.redeem(USER, card.getId());
        assertNull(r.biller());
        verify(billers, never()).save(any());
    }

    @Test
    void redeemingNeedsFiveHundredPoints() {
        Card few = CardFixtures.creditCard(USER, new BigDecimal("1000"), null, 499, CARD_DUE, NOW);
        lockable(few);
        ApiException e = assertThrows(ApiException.class, () -> service.redeem(USER, few.getId()));
        assertEquals(422, e.status().value());
        assertEquals("NOT_ENOUGH_POINTS", e.code());
        assertEquals(499, few.getRewardPoints());
        assertTrue(published.isEmpty());
    }
}
