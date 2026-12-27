package com.nexabank.bills;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.bills.BillPaymentService.BillPaid;
import com.nexabank.bills.BillPaymentService.PayRequest;
import com.nexabank.cards.Card;
import com.nexabank.cards.CardFixtures;
import com.nexabank.cards.CardRepository;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import com.nexabank.ledger.Account;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerEntry;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.OutboundLimits;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

class BillPaymentServiceTest {

    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    private static final String FROM = "acc_salaryxxxxxxxxxxxxx";
    private static final Instant NOW = Instant.parse("2026-12-27T10:30:15.123Z");
    private static final Instant CARD_DUE = Instant.parse("2027-01-05T04:30:00Z");

    private final LedgerService ledger = mock(LedgerService.class);
    private final OutboundLimits outbound = mock(OutboundLimits.class);
    private final BillerRepository billers = mock(BillerRepository.class);
    private final CardRepository cards = mock(CardRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final List<Object> published = new ArrayList<>();
    private final ApplicationEventPublisher events = published::add;
    private final BillPaymentService service = new BillPaymentService(ledger, outbound, billers, cards, audit, events,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final ArgumentCaptor<Posting> posting = ArgumentCaptor.forClass(Posting.class);

    @BeforeEach
    void stubs() {
        LedgerEntry entry = mock(LedgerEntry.class);
        when(entry.getId()).thenReturn("txn_bbbbbbbbbbbbbbbbbbbb");
        when(entry.getReference()).thenReturn("UPI6301234567");
        Account account = mock(Account.class);
        when(account.getId()).thenReturn(FROM);
        when(account.masked()).thenReturn("••4021");
        when(ledger.debit(posting.capture())).thenReturn(new Posted(entry, account));
        when(cards.lockCreditCardsEndingIn(anyString(), anyString())).thenReturn(List.of());
    }

    private Biller saved(String category, String provider, String consumer, String nickname, String due) {
        Biller b = new Biller(USER, category, provider, consumer, nickname, new BigDecimal(due), NOW.plusSeconds(86_400),
                Biller.DUE, false, NOW.minusSeconds(86_400));
        when(billers.lockByIdAndUserId(b.getId(), USER)).thenReturn(Optional.of(b));
        return b;
    }

    @Test
    void aBillIsPaidAndMarkedPaid() {
        Biller b = saved("electricity", "BESCOM", "7704219983", "Home electricity", "2340");
        BillPaid paid = service.pay(USER, b.getId(), new PayRequest(new BigDecimal("2340.00"), FROM));

        Posting p = posting.getValue();
        assertEquals(EntryKind.BILL_PAYMENT, p.kind());
        assertEquals(FROM, p.accountId());
        assertEquals(new BigDecimal("2340.00"), p.amount());
        assertEquals("BESCOM", p.title());
        assertEquals("Home electricity · Bill payment", p.subtitle());
        assertEquals("bills", p.category());
        assertEquals("UPI", p.mode());
        assertEquals(b.getId(), p.relatedId());

        assertEquals(Money.ZERO, b.getAmountDue());
        assertEquals(Biller.PAID, b.getStatus());
        assertEquals("paid", paid.biller().status());
        assertNull(paid.card());
        assertNotNull(paid.transaction());

        CustomerAlert alert = (CustomerAlert) published.getFirst();
        assertEquals("debit", alert.kind());
        assertEquals("BESCOM bill paid", alert.title());
        assertEquals(Money.format(new BigDecimal("2340")) + " · Ref UPI6301234567", alert.body());
        assertEquals("/app/bills", alert.link());
        verify(audit).record(eq(AuditActions.BILL_PAYMENT), eq(AuditService.SUCCESS), eq(USER), contains("from=••4021"));

        // The customer row first, then the biller, then the limits on money out, then the account.
        InOrder order = inOrder(ledger, billers, outbound);
        order.verify(ledger).lockCustomer(USER);
        order.verify(billers).lockByIdAndUserId(b.getId(), USER);
        order.verify(outbound).check(any(), eq(new BigDecimal("2340.00")), eq(b.getCreatedAt()));
        order.verify(ledger).debit(any());
    }

    @Test
    void aFixedBillIsPaidInFull() {
        Biller b = saved("electricity", "BESCOM", "7704219983", "Home electricity", "2340");
        ApiException e = assertThrows(ApiException.class,
                () -> service.pay(USER, b.getId(), new PayRequest(new BigDecimal("1000.00"), FROM)));
        assertEquals(422, e.status().value());
        assertEquals("BILL_AMOUNT", e.code());
        assertEquals("Pay the full amount due on this bill.", e.getMessage());
        verify(ledger, never()).debit(any());
        assertEquals(Biller.DUE, b.getStatus());
    }

    @Test
    void aBillWithNothingDueCanBePaidEarlyUpToItsLargestBill() {
        Biller b = saved("electricity", "BESCOM", "7704219983", "Home electricity", "0");
        service.pay(USER, b.getId(), new PayRequest(new BigDecimal("500.00"), FROM));
        assertEquals(new BigDecimal("500.00"), posting.getValue().amount());

        ApiException e = assertThrows(ApiException.class,
                () -> service.pay(USER, b.getId(), new PayRequest(new BigDecimal("4200.01"), FROM)));
        assertEquals(422, e.status().value());
        assertEquals("BILL_AMOUNT", e.code());
        assertEquals("Nothing is due on this bill. You can pay up to " + Money.format(new BigDecimal("4200"))
                + " in advance.", e.getMessage());
        service.pay(USER, b.getId(), new PayRequest(new BigDecimal("4200.00"), FROM));
        assertEquals(new BigDecimal("4200.00"), posting.getValue().amount());
    }

    @Test
    void aRefusalFromTheLimitsOnMoneyOutPaysNothing() {
        Biller b = saved("electricity", "BESCOM", "7704219983", "Home electricity", "2340");
        doThrow(ApiException.rule("NEW_PAYEE_LIMIT", "over")).when(outbound).check(any(), any(), any());
        ApiException e = assertThrows(ApiException.class,
                () -> service.pay(USER, b.getId(), new PayRequest(new BigDecimal("2340.00"), FROM)));
        assertEquals("NEW_PAYEE_LIMIT", e.code());
        verify(ledger, never()).debit(any());
        assertEquals(Biller.DUE, b.getStatus());
        assertEquals(new BigDecimal("2340.00"), b.getAmountDue());
        assertTrue(published.isEmpty());
        verify(audit, never()).record(eq(AuditActions.BILL_PAYMENT), any(), any(), any());
    }

    @Test
    void theCustomersOwnCardIsPaidThroughItsBiller() {
        Card card = CardFixtures.creditCard(USER, new BigDecimal("42000"), new BigDecimal("2100"), 1800, CARD_DUE, NOW);
        when(cards.lockCreditCardsEndingIn(USER, "4417")).thenReturn(List.of(card));
        Biller b = saved("credit-card", "NexaOne Metal", "4417", "NexaOne Metal ••4417", "42000");

        BillPaid paid = service.pay(USER, b.getId(), new PayRequest(new BigDecimal("5000.00"), FROM));

        assertEquals(new BigDecimal("37000.00"), card.getUsed());
        assertEquals(Money.ZERO, card.getMinDue());
        assertEquals(NOW, card.getUpdatedAt());
        // The biller keeps showing the card's bill, not "paid".
        assertEquals(new BigDecimal("37000.00"), b.getAmountDue());
        assertEquals(Biller.DUE, b.getStatus());
        assertEquals(CARD_DUE, b.getDueDate());
        assertNotNull(paid.card());
        assertEquals(new BigDecimal("37000.00"), paid.card().used());
        verify(audit).record(eq(AuditActions.BILL_PAYMENT), eq(AuditService.SUCCESS), eq(USER),
                contains("card=" + card.getId()));
        // Paying one's own card is not money leaving the bank.
        verify(outbound, never()).check(any(), any(), any());
    }

    @Test
    void payingAllOfTheCardsBillLeavesItsBillerPaid() {
        Card card = CardFixtures.creditCard(USER, new BigDecimal("42000"), new BigDecimal("2100"), 0, CARD_DUE, NOW);
        when(cards.lockCreditCardsEndingIn(USER, "4417")).thenReturn(List.of(card));
        Biller b = saved("credit-card", "NexaOne Metal", "4417", "NexaOne Metal ••4417", "42000");
        service.pay(USER, b.getId(), new PayRequest(new BigDecimal("42000.00"), FROM));
        assertEquals(Money.ZERO, card.getUsed());
        assertEquals(Biller.PAID, b.getStatus());
    }

    @Test
    void anotherBanksCardWithTheSameDigitsIsAnOrdinaryBill() {
        Card card = CardFixtures.creditCard(USER, new BigDecimal("42000"), new BigDecimal("2100"), 0, CARD_DUE, NOW);
        when(cards.lockCreditCardsEndingIn(USER, "4417")).thenReturn(List.of(card));
        Biller b = saved("credit-card", "Other bank card", "4417", "Credit Card · Other bank card", "15000");

        BillPaid paid = service.pay(USER, b.getId(), new PayRequest(new BigDecimal("5000.00"), FROM));

        assertEquals(new BigDecimal("42000.00"), card.getUsed());
        assertEquals(Biller.PAID, b.getStatus());
        assertNull(paid.card());
        verify(outbound).check(any(), eq(new BigDecimal("5000.00")), eq(b.getCreatedAt()));
    }

    @Test
    void theCardIsNotPaidMoreThanItOwes() {
        Card card = CardFixtures.creditCard(USER, new BigDecimal("1000"), new BigDecimal("200"), 0, CARD_DUE, NOW);
        when(cards.lockCreditCardsEndingIn(USER, "4417")).thenReturn(List.of(card));
        Biller b = saved("credit-card", "NexaOne Metal", "4417", "NexaOne Metal ••4417", "1000");

        ApiException e = assertThrows(ApiException.class,
                () -> service.pay(USER, b.getId(), new PayRequest(new BigDecimal("5000.00"), FROM)));
        assertEquals("CARD_AMOUNT", e.code());
        assertEquals("You only owe " + Money.format(new BigDecimal("1000")) + ".", e.getMessage());
        verify(ledger, never()).debit(any());
    }

    @Test
    void someoneElsesBillerIsNotFound() {
        when(billers.lockByIdAndUserId(anyString(), anyString())).thenReturn(Optional.empty());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.pay(USER, "bil_nobodyxxxxxxxxxxxxx", new PayRequest(BigDecimal.TEN, FROM))).status().value());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.pay(USER, " ", new PayRequest(BigDecimal.TEN, FROM))).status().value());
        verify(ledger, never()).debit(any());
    }

    @Test
    void theRequestIsCheckedBeforeTheStepUpTokenIsSpent() {
        PayRequest ok = service.validate(new PayRequest(new BigDecimal("1500.5"), " " + FROM + " "));
        assertEquals(new BigDecimal("1500.50"), ok.amount());
        assertEquals(FROM, ok.fromAccountId());

        assertField("amount", () -> service.validate(null));
        assertField("amount", () -> service.validate(new PayRequest(new BigDecimal("0"), FROM)));
        assertField("amount", () -> service.validate(new PayRequest(new BigDecimal("10.005"), FROM)));
        ApiException big = assertField("amount", () -> service.validate(new PayRequest(new BigDecimal("200000.01"), FROM)));
        assertEquals("Bill payments are limited to ₹2,00,000 per transaction.", big.getMessage());
        assertField("fromAccountId", () -> service.validate(new PayRequest(BigDecimal.TEN, null)));
        assertField("fromAccountId", () -> service.validate(new PayRequest(BigDecimal.TEN, "  ")));
    }

    private static ApiException assertField(String field, org.junit.jupiter.api.function.Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(400, e.status().value());
        assertTrue(e.fields().containsKey(field), () -> "expected " + field + " in " + e.fields());
        return e;
    }
}
