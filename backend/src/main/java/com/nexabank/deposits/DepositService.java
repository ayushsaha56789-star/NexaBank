package com.nexabank.deposits;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.ledger.Account;
import com.nexabank.ledger.AccountView;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
import com.nexabank.ledger.TransactionView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Opening a fixed deposit from the Savings page: the amount leaves a savings, salary or current
 * account and a new fixed-deposit account opens holding it.
 *
 * <p>The rate is the server's ({@link FdRates}), with the senior-citizen bonus from the
 * customer's date of birth; the rate the app sends with its preview is not read. The texts are
 * the mock's: "Fixed Deposit opened", "12 months @ 6.9% p.a.", and the account is "Fixed Deposit
 * · 12 months". The app writes the "Fixed Deposit opened" notification itself.
 */
@Service
public class DepositService {

    private final LedgerService ledger;
    private final BirthDates birthDates;
    private final AuditService audit;

    public DepositService(LedgerService ledger, BirthDates birthDates, AuditService audit) {
        this.ledger = ledger;
        this.birthDates = birthDates;
        this.audit = audit;
    }

    /** The body of {@code POST /deposits}. */
    public record DepositRequest(BigDecimal amount, Integer months, String fromAccountId) {
    }

    /** The debit from the paying account, that account after it, and the new deposit. */
    public record DepositOpened(TransactionView transaction, AccountView account, AccountView deposit) {
    }

    /** The amount and term, before anything is locked; the amount comes back at two decimals. */
    public DepositRequest validate(DepositRequest raw) {
        DepositRequest r = raw == null ? new DepositRequest(null, null, null) : raw;
        FdRates.amountProblem(r.amount()).ifPresent(m -> {
            throw ApiException.invalidField("amount", m);
        });
        FdRates.termProblem(r.months()).ifPresent(m -> {
            throw ApiException.invalidField("months", m);
        });
        if (r.fromAccountId() == null || r.fromAccountId().isBlank()) {
            throw ApiException.invalidField("fromAccountId", "Choose the account to pay from.");
        }
        return new DepositRequest(r.amount().setScale(2, RoundingMode.UNNECESSARY), r.months(), r.fromAccountId().strip());
    }

    /** {@code POST /deposits}, inside the idempotent action's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public DepositOpened open(String userId, DepositRequest req) {
        ledger.lockCustomer(userId);
        FdRates.Quote q = FdRates.quote(req.amount(), req.months(), birthDates.of(userId).orElse(null), ledger.today());

        Posted out = ledger.debit(Posting.of(userId, req.fromAccountId(), q.principal(), EntryKind.DEPOSIT_FUNDING)
                .title(FdRates.OPEN_TITLE)
                .subtitle(FdRates.openSubtitle(q.months(), q.rate()))
                .category(FdRates.OPEN_CATEGORY)
                .mode(FdRates.OPEN_MODE)
                .build());
        // The paying account's nominee carries over, as the mock takes the first account's.
        Account fd = ledger.openAccount(userId, Account.FIXED_DEPOSIT, FdRates.accountName(q.months()), q.rate(),
                q.months(), q.maturityDate(), q.maturityAmount(), out.account().getNominee());
        Posted in = ledger.credit(Posting.of(userId, fd.getId(), q.principal(), EntryKind.DEPOSIT_OPENING)
                .title(FdRates.OPEN_TITLE)
                .subtitle("From " + out.account().getName())
                .category(FdRates.OPEN_CATEGORY)
                .mode(FdRates.OPEN_MODE)
                .relatedId(out.entry().getId())
                .build());

        audit.record(AuditActions.DEPOSIT_OPEN, AuditService.SUCCESS, userId, "txn=" + out.entry().getId() + " deposit="
                + fd.getId() + " amount=" + q.principal().toPlainString() + " months=" + q.months() + " rate="
                + q.rate().toPlainString() + (q.senior() ? " senior" : "") + " from=" + out.account().masked());
        var view = out.view();
        return new DepositOpened(view.transaction(), view.account(), AccountView.of(in.account()));
    }
}
