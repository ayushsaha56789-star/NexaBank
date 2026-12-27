package com.nexabank.deposits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
import com.nexabank.common.ApiException;
import com.nexabank.deposits.DepositService.DepositOpened;
import com.nexabank.deposits.DepositService.DepositRequest;
import com.nexabank.ledger.Account;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerEntry;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class DepositServiceTest {

    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    private static final String FROM = "acc_salaryxxxxxxxxxxxxx";
    private static final String FD = "acc_fixeddepositxxxxxx";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 27);

    private final LedgerService ledger = mock(LedgerService.class);
    private final AuditService audit = mock(AuditService.class);
    private Optional<LocalDate> dob = Optional.of(LocalDate.of(1992, 4, 18));
    private final DepositService service = new DepositService(ledger, userId -> dob, audit);

    private final ArgumentCaptor<Posting> debit = ArgumentCaptor.forClass(Posting.class);
    private final ArgumentCaptor<Posting> credit = ArgumentCaptor.forClass(Posting.class);
    private Account deposit;

    @BeforeEach
    void stubs() {
        when(ledger.today()).thenReturn(TODAY);

        LedgerEntry out = mock(LedgerEntry.class);
        when(out.getId()).thenReturn("txn_outxxxxxxxxxxxxxxxxx");
        Account salary = mock(Account.class);
        when(salary.getId()).thenReturn(FROM);
        when(salary.getName()).thenReturn("Salary Account");
        when(salary.getNominee()).thenReturn("Priya Sharma");
        when(salary.masked()).thenReturn("••4021");
        when(ledger.debit(debit.capture())).thenReturn(new Posted(out, salary));

        deposit = mock(Account.class);
        when(deposit.getId()).thenReturn(FD);
        when(deposit.getType()).thenReturn(Account.FIXED_DEPOSIT);
        when(ledger.openAccount(anyString(), anyString(), anyString(), any(), anyInt(), any(), any(), any()))
                .thenReturn(deposit);
        when(ledger.credit(credit.capture())).thenReturn(new Posted(mock(LedgerEntry.class), deposit));
    }

    @Test
    void aDepositIsOpenedFromTheChosenAccount() {
        FdRates.Quote q = FdRates.quote(new BigDecimal("100000.00"), 12, null, TODAY);
        DepositOpened opened = service.open(USER, new DepositRequest(new BigDecimal("100000.00"), 12, FROM));

        Posting d = debit.getValue();
        assertEquals(EntryKind.DEPOSIT_FUNDING, d.kind());
        assertEquals(FROM, d.accountId());
        assertEquals(new BigDecimal("100000.00"), d.amount());
        assertEquals("Fixed Deposit opened", d.title());
        assertEquals("12 months @ 6.9% p.a.", d.subtitle());
        assertEquals("investments", d.category());
        assertEquals("IMPS", d.mode());

        // The paying account's nominee carries over.
        verify(ledger).openAccount(USER, Account.FIXED_DEPOSIT, "Fixed Deposit · 12 months", new BigDecimal("6.90"), 12,
                LocalDate.of(2027, 12, 27), q.maturityAmount(), "Priya Sharma");

        Posting c = credit.getValue();
        assertEquals(EntryKind.DEPOSIT_OPENING, c.kind());
        assertEquals(FD, c.accountId());
        assertEquals(new BigDecimal("100000.00"), c.amount());
        assertEquals("Fixed Deposit opened", c.title());
        assertEquals("From Salary Account", c.subtitle());
        assertEquals("txn_outxxxxxxxxxxxxxxxxx", c.relatedId());

        assertEquals(FD, opened.deposit().id());
        assertEquals(FROM, opened.account().id());
        verify(audit).record(eq(AuditActions.DEPOSIT_OPEN), eq(AuditService.SUCCESS), eq(USER), contains("rate=6.90"));

        // The customer row first, then the money out, the new account, and the money in.
        InOrder order = inOrder(ledger);
        order.verify(ledger).lockCustomer(USER);
        order.verify(ledger).debit(any());
        order.verify(ledger).openAccount(anyString(), anyString(), anyString(), any(), anyInt(), any(), any(), any());
        order.verify(ledger).credit(any());
    }

    @Test
    void aSeniorCitizenGetsTheBonusFromTheirDateOfBirth() {
        dob = Optional.of(LocalDate.of(1966, 12, 27));
        service.open(USER, new DepositRequest(new BigDecimal("50000.00"), 15, FROM));
        assertEquals("15 months @ 7.75% p.a.", debit.getValue().subtitle());
        verify(ledger).openAccount(eq(USER), eq(Account.FIXED_DEPOSIT), eq("Fixed Deposit · 15 months"),
                eq(new BigDecimal("7.75")), eq(15), any(), any(), any());
        verify(audit).record(eq(AuditActions.DEPOSIT_OPEN), eq(AuditService.SUCCESS), eq(USER), contains(" senior"));
    }

    @Test
    void aDayShortOfSixtyIsNotSenior() {
        dob = Optional.of(LocalDate.of(1966, 12, 28));
        service.open(USER, new DepositRequest(new BigDecimal("50000.00"), 15, FROM));
        assertEquals("15 months @ 7.25% p.a.", debit.getValue().subtitle());
    }

    @Test
    void anUnknownDateOfBirthGetsTheRegularRate() {
        dob = Optional.empty();
        service.open(USER, new DepositRequest(new BigDecimal("10000.00"), 36, FROM));
        assertEquals("36 months @ 6.75% p.a.", debit.getValue().subtitle());
    }

    @Test
    void whenTheDebitFailsNoDepositIsOpened() {
        when(ledger.debit(any())).thenThrow(ApiException.rule("INSUFFICIENT_FUNDS", "Insufficient balance in Salary Account."));
        ApiException e = assertThrows(ApiException.class,
                () -> service.open(USER, new DepositRequest(new BigDecimal("100000.00"), 12, FROM)));
        assertEquals("INSUFFICIENT_FUNDS", e.code());
        verify(ledger, never()).openAccount(anyString(), anyString(), anyString(), any(), anyInt(), any(), any(), any());
        verify(ledger, never()).credit(any());
    }

    @Test
    void theRequestIsCheckedFieldByField() {
        DepositRequest ok = service.validate(new DepositRequest(new BigDecimal("25000"), 24, " " + FROM + " "));
        assertEquals(new BigDecimal("25000.00"), ok.amount());
        assertEquals(24, ok.months());
        assertEquals(FROM, ok.fromAccountId());

        assertField("amount", "The minimum deposit is ₹10,000.", null);
        assertField("amount", "The minimum deposit is ₹10,000.", new DepositRequest(new BigDecimal("9999.99"), 12, FROM));
        assertField("amount", "You can open up to ₹10,00,000 online. Visit a branch for more.",
                new DepositRequest(new BigDecimal("1000000.01"), 12, FROM));
        assertField("amount", "Amounts can have at most 2 decimal places.",
                new DepositRequest(new BigDecimal("10000.001"), 12, FROM));
        for (Integer months : new Integer[] {null, 5, 61}) {
            assertField("months", "Choose a term between 6 and 60 months.",
                    new DepositRequest(new BigDecimal("10000"), months, FROM));
        }
        assertField("fromAccountId", "Choose the account to pay from.", new DepositRequest(new BigDecimal("10000"), 6, null));
    }

    private void assertField(String field, String message, DepositRequest req) {
        ApiException e = assertThrows(ApiException.class, () -> service.validate(req));
        assertEquals(400, e.status().value());
        assertEquals(List.of(field), List.copyOf(e.fields().keySet()));
        assertEquals(message, e.getMessage());
    }
}
