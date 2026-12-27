package com.nexabank.transfers;

import java.math.BigDecimal;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import com.nexabank.common.Text;
import com.nexabank.config.NexaProperties;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.MoneyMovement;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;

/**
 * "Add money" top-ups from another bank or app.
 *
 * <p>There is no payment gateway behind this yet, so a top-up creates money out of nothing.
 * That is fine in a demo sandbox and never acceptable with real customers, so it is refused
 * unless demo mode is on. Wiring a gateway means crediting only after the gateway confirms the
 * collection (a webhook, idempotent on the gateway's reference), not on the customer's say-so.
 */
@Service
public class AddMoneyService {

    private static final int SOURCE_MAX = 60;

    private final LedgerService ledger;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final NexaProperties.Limits limits;
    private final boolean enabled;

    public AddMoneyService(LedgerService ledger, AuditService audit, ApplicationEventPublisher events,
            NexaProperties props) {
        this.ledger = ledger;
        this.audit = audit;
        this.events = events;
        this.limits = props.limits();
        this.enabled = props.demo().enabled();
    }

    public record AddMoneyRequest(BigDecimal amount, String source) {
    }

    /** Shape and per-payment limit; returns the request normalized, for the fingerprint. */
    public AddMoneyRequest validate(AddMoneyRequest raw) {
        if (!enabled) {
            throw ApiException.forbidden("ADD_MONEY_UNAVAILABLE", "Adding money from another bank isn't available yet.");
        }
        BigDecimal amount = Money.requireAmount(raw.amount(), Money.COLUMN_MAX);
        if (amount.compareTo(limits.addMoneyMax()) > 0) {
            throw ApiException.rule("LIMIT_EXCEEDED",
                    "You can add up to " + Money.format(limits.addMoneyMax()) + " at a time.");
        }
        String source = Text.require("source", raw.source(), SOURCE_MAX, "Source");
        return new AddMoneyRequest(amount, source);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public MoneyMovement addMoney(String userId, String accountId, AddMoneyRequest req) {
        ledger.lockCustomer(userId);
        BigDecimal today = ledger.creditedSince(userId, EntryKind.ADD_MONEY, ledger.startOfToday());
        if (today.add(req.amount()).compareTo(limits.addMoneyDaily()) > 0) {
            BigDecimal left = limits.addMoneyDaily().subtract(today).max(BigDecimal.ZERO);
            throw ApiException.rule("DAILY_LIMIT", "You can add up to " + Money.format(limits.addMoneyDaily())
                    + " a day" + (left.signum() > 0 ? "; " + Money.format(left) + " left today." : ". Try again tomorrow."));
        }
        Posted posted = ledger.credit(Posting.of(userId, accountId, req.amount(), EntryKind.ADD_MONEY)
                .title("Money added")
                .subtitle("From " + req.source())
                .category("income")
                .mode("UPI")
                .build());
        events.publishEvent(new CustomerAlert(userId, "credit", Money.format(req.amount()) + " added",
                "Credited to " + posted.account().getName() + " from " + req.source() + ".", "/app/accounts"));
        audit.record(AuditActions.ADD_MONEY, AuditService.SUCCESS, userId, "txn=" + posted.entry().getId()
                + " amount=" + req.amount().toPlainString() + " to=" + posted.account().masked());
        return posted.view();
    }
}
