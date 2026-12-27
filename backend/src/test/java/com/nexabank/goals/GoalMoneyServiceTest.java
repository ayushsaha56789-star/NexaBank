package com.nexabank.goals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import com.nexabank.goals.GoalMoneyService.CloseRequest;
import com.nexabank.goals.GoalMoneyService.FundRequest;
import com.nexabank.goals.GoalMoneyService.GoalClosed;
import com.nexabank.goals.GoalMoneyService.GoalFunded;
import com.nexabank.ledger.Account;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerEntry;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

class GoalMoneyServiceTest {

    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    private static final String FROM = "acc_salaryxxxxxxxxxxxxx";
    private static final Instant NOW = Instant.parse("2026-12-27T10:30:15.123Z");

    private final LedgerService ledger = mock(LedgerService.class);
    private final SavingsGoalRepository goals = mock(SavingsGoalRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final List<Object> published = new ArrayList<>();
    private final ApplicationEventPublisher events = published::add;
    private final GoalMoneyService service = new GoalMoneyService(ledger, goals, audit, events,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final ArgumentCaptor<Posting> posting = ArgumentCaptor.forClass(Posting.class);

    private SavingsGoal goa;

    @BeforeEach
    void stubs() {
        LedgerEntry entry = mock(LedgerEntry.class);
        when(entry.getId()).thenReturn("txn_bbbbbbbbbbbbbbbbbbbb");
        Account account = mock(Account.class);
        when(account.getName()).thenReturn("Salary Account");
        when(account.masked()).thenReturn("••4021");
        Posted posted = new Posted(entry, account);
        when(ledger.debit(posting.capture())).thenReturn(posted);
        when(ledger.credit(posting.capture())).thenReturn(posted);

        goa = new SavingsGoal(USER, "Goa trip", "plane", new BigDecimal("100000"), LocalDate.of(2027, 6, 30), "ocean",
                new BigDecimal("10000"), LocalDate.of(2026, 10, 1), NOW.minusSeconds(86_400));
        goa.seedSaved(new BigDecimal("40000"));
        when(goals.lockByIdAndUserId(goa.getId(), USER)).thenReturn(Optional.of(goa));
    }

    @Test
    void fundingMovesMoneyIntoTheGoal() {
        GoalFunded funded = service.fund(USER, goa.getId(), new FundRequest(new BigDecimal("10000.00"), FROM));

        Posting p = posting.getValue();
        assertEquals(EntryKind.GOAL_FUNDING, p.kind());
        assertEquals(FROM, p.accountId());
        assertEquals("Goa trip", p.title());
        assertEquals("Moved to savings goal", p.subtitle());
        assertEquals("investments", p.category());
        assertEquals("IMPS", p.mode());
        assertEquals(goa.getId(), p.relatedId());

        assertEquals(new BigDecimal("50000.00"), goa.getSaved());
        assertEquals(NOW, goa.getUpdatedAt());
        assertEquals(new BigDecimal("50000.00"), funded.goal().saved());
        assertNotNull(funded.transaction());
        // The mock sends no notification for this.
        assertTrue(published.isEmpty());
        verify(audit).record(eq(AuditActions.GOAL_FUNDING), eq(AuditService.SUCCESS), eq(USER), contains("amount=10000.00"));

        InOrder order = inOrder(ledger, goals);
        order.verify(ledger).lockCustomer(USER);
        order.verify(goals).lockByIdAndUserId(goa.getId(), USER);
        order.verify(ledger).debit(any());
    }

    @Test
    void aGoalIsNotFundedPastItsTarget() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.fund(USER, goa.getId(), new FundRequest(new BigDecimal("60000.01"), FROM)));
        assertEquals(422, e.status().value());
        assertEquals("GOAL_AMOUNT", e.code());
        assertEquals("Only ₹60,000 left to reach this goal.", e.getMessage());
        verify(ledger, never()).debit(any());
        assertEquals(new BigDecimal("40000.00"), goa.getSaved());

        // Exactly what is left is fine.
        service.fund(USER, goa.getId(), new FundRequest(new BigDecimal("60000.00"), FROM));
        assertEquals(new BigDecimal("100000.00"), goa.getSaved());
    }

    @Test
    void someoneElsesGoalIsNotFound() {
        when(goals.lockByIdAndUserId("gol_someoneelsesxxxxxxx", USER)).thenReturn(Optional.empty());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.fund(USER, "gol_someoneelsesxxxxxxx", new FundRequest(BigDecimal.TEN, FROM))).status().value());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.close(USER, "gol_someoneelsesxxxxxxx", new CloseRequest(FROM))).status().value());
        verify(ledger, never()).debit(any());
        verify(goals, never()).delete(any());
    }

    @Test
    void theFundRequestIsCheckedFirst() {
        FundRequest ok = service.validate(new FundRequest(new BigDecimal("2500"), " " + FROM));
        assertEquals(new BigDecimal("2500.00"), ok.amount());
        assertEquals(FROM, ok.fromAccountId());

        ApiException big = assertThrows(ApiException.class,
                () -> service.validate(new FundRequest(new BigDecimal("200000.01"), FROM)));
        assertEquals("You can move up to ₹2,00,000 at a time.", big.getMessage());
        assertTrue(big.fields().containsKey("amount"));
        assertTrue(assertThrows(ApiException.class, () -> service.validate(null)).fields().containsKey("amount"));
        assertTrue(assertThrows(ApiException.class, () -> service.validate(new FundRequest(BigDecimal.ONE, "")))
                .fields().containsKey("fromAccountId"));
    }

    @Test
    void closingAGoalWithMoneyNeedsAnAccountToMoveItTo() {
        ApiException e = assertThrows(ApiException.class, () -> service.close(USER, goa.getId(), new CloseRequest(null)));
        assertEquals(400, e.status().value());
        assertTrue(e.fields().containsKey("refundTo"));
        assertEquals("Choose an account to move ₹40,000 back to.", e.getMessage());
        verify(goals, never()).delete(any());
        verify(ledger, never()).credit(any());
    }

    @Test
    void closingAGoalMovesItsMoneyBack() {
        GoalClosed closed = service.close(USER, goa.getId(), new CloseRequest(FROM));

        Posting p = posting.getValue();
        assertEquals(EntryKind.GOAL_REFUND, p.kind());
        assertEquals(FROM, p.accountId());
        assertEquals(new BigDecimal("40000.00"), p.amount());
        assertEquals("Money added", p.title());
        assertEquals("From goal “Goa trip”", p.subtitle());
        assertEquals("income", p.category());
        assertEquals("UPI", p.mode());
        assertEquals(goa.getId(), p.relatedId());
        assertNotNull(closed.refund());

        CustomerAlert alert = (CustomerAlert) published.getFirst();
        assertEquals("credit", alert.kind());
        assertEquals(Money.format(new BigDecimal("40000")) + " added", alert.title());
        assertEquals("Credited to Salary Account from goal “Goa trip”.", alert.body());
        assertEquals("/app/accounts", alert.link());

        InOrder order = inOrder(ledger, goals, audit);
        order.verify(ledger).lockCustomer(USER);
        order.verify(goals).lockByIdAndUserId(goa.getId(), USER);
        order.verify(ledger).credit(any());
        order.verify(goals).delete(goa);
        order.verify(audit).record(eq(AuditActions.GOAL_DELETE), eq(AuditService.SUCCESS), eq(USER),
                contains("refund=40000.00"));
    }

    @Test
    void anEmptyGoalIsJustDeleted() {
        SavingsGoal empty = new SavingsGoal(USER, "New laptop", "laptop", new BigDecimal("90000"),
                LocalDate.of(2027, 3, 31), "violet", new BigDecimal("30000"), LocalDate.of(2026, 12, 1), NOW);
        when(goals.lockByIdAndUserId(empty.getId(), USER)).thenReturn(Optional.of(empty));

        GoalClosed closed = service.close(USER, empty.getId(), GoalMoneyService.closeRequest(null));

        assertNull(closed.refund());
        verify(goals).delete(empty);
        verify(ledger, never()).credit(any());
        assertTrue(published.isEmpty());
    }

    @Test
    void theRefundAccountFromTheQueryString() {
        assertNull(GoalMoneyService.closeRequest(null).refundTo());
        assertNull(GoalMoneyService.closeRequest("   ").refundTo());
        assertEquals(FROM, GoalMoneyService.closeRequest(" " + FROM + " ").refundTo());
    }
}
