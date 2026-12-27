package com.nexabank.transfers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.audit.AuditActions;
import com.nexabank.auth.User;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Ids;
import com.nexabank.common.Masking;
import com.nexabank.common.Money;
import com.nexabank.common.PaymentIds;
import com.nexabank.common.Text;
import com.nexabank.config.NexaProperties;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.MoneyMovement;
import com.nexabank.ledger.OutboundLimits;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
import com.nexabank.payees.Payee;
import com.nexabank.payees.PayeeService;

/**
 * Payments out of the bank: IMPS, NEFT and RTGS to a saved payee, and UPI to a UPI id.
 *
 * <p>Checks, in order: the request's shape; the per-mode limits (IMPS up to ₹5 lakh, NEFT up to
 * ₹1 crore, RTGS ₹2 lakh to ₹1 crore, UPI ₹1 lakh per payment and per day); the customer-wide
 * limits on money leaving the bank ({@link OutboundLimits}: after an MPIN reset, to payees added
 * in the last 24 hours, and per day); then the debit itself (own account, open, not a deposit,
 * enough balance). The customer lock is taken before the limit totals are read, so two payments
 * at once can't both pass a limit only one of them fits.
 *
 * <p>The payee's bank is outside NexaBank, so a transfer only debits; no other customer's
 * account is credited, even if the number happens to be a NexaBank number.
 */
@Service
public class TransferService {

    public static final Set<String> MODES = Set.of("UPI", "IMPS", "NEFT", "RTGS");
    private static final int NOTE_MAX = 140;
    static final int MAX_UPI_CONTACTS = 200;

    private final LedgerService ledger;
    private final OutboundLimits outbound;
    private final PayeeService payees;
    private final UpiContactRepository contacts;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final NexaProperties.Limits limits;
    private final Clock clock;

    public TransferService(LedgerService ledger, OutboundLimits outbound, PayeeService payees,
            UpiContactRepository contacts, AuditService audit, ApplicationEventPublisher events, NexaProperties props,
            Clock clock) {
        this.ledger = ledger;
        this.outbound = outbound;
        this.payees = payees;
        this.contacts = contacts;
        this.audit = audit;
        this.events = events;
        this.limits = props.limits();
        this.clock = clock;
    }

    /**
     * A transfer request as sent. Bank modes carry {@code payeeId}; UPI carries {@code upiId}
     * and {@code payeeName} instead.
     */
    public record TransferRequest(String fromAccountId, BigDecimal amount, String mode, String note, String payeeId,
            String upiId, String payeeName) {
    }

    /**
     * Checks the request's shape and limits that need no data, and returns it normalized
     * (amount at scale 2, mode upper-case, cleaned text). Call before claiming the idempotency
     * key, and use the result as the fingerprint and for {@link #transfer}.
     */
    public TransferRequest validate(TransferRequest raw) {
        String mode = raw.mode() == null ? "" : raw.mode().strip().toUpperCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            throw ApiException.invalidField("mode", "Choose UPI, IMPS, NEFT or RTGS.");
        }
        if (raw.fromAccountId() == null || raw.fromAccountId().isBlank()) {
            throw ApiException.invalidField("fromAccountId", "Choose the account to pay from.");
        }
        BigDecimal amount = Money.requireAmount(raw.amount(), Money.COLUMN_MAX);
        checkModeLimit(mode, amount);
        String note = Text.optional("note", raw.note(), NOTE_MAX, "Note");
        if ("UPI".equals(mode)) {
            String upiId = PaymentIds.upiId("upiId", raw.upiId());
            String name = raw.payeeName() == null || raw.payeeName().isBlank() ? upiId
                    : PaymentIds.beneficiaryName("payeeName", raw.payeeName());
            return new TransferRequest(raw.fromAccountId().strip(), amount, mode, note, null, upiId, name);
        }
        if (raw.payeeId() == null || raw.payeeId().isBlank()) {
            throw ApiException.invalidField("payeeId", "Choose a payee.");
        }
        return new TransferRequest(raw.fromAccountId().strip(), amount, mode, note, raw.payeeId().strip(), null, null);
    }

    private void checkModeLimit(String mode, BigDecimal amount) {
        switch (mode) {
            case "IMPS" -> {
                if (amount.compareTo(limits.impsMax()) > 0) {
                    throw limit("IMPS payments can be up to " + Money.format(limits.impsMax())
                            + ". Use NEFT or RTGS for more.");
                }
            }
            case "NEFT" -> {
                if (amount.compareTo(limits.neftMax()) > 0) {
                    throw limit("NEFT payments can be up to " + Money.format(limits.neftMax()) + ".");
                }
            }
            case "RTGS" -> {
                if (amount.compareTo(limits.rtgsMin()) < 0) {
                    throw limit("RTGS is for " + Money.format(limits.rtgsMin()) + " and above. Use IMPS or NEFT.");
                }
                if (amount.compareTo(limits.rtgsMax()) > 0) {
                    throw limit("RTGS payments can be up to " + Money.format(limits.rtgsMax()) + ".");
                }
            }
            case "UPI" -> {
                if (amount.compareTo(limits.upiMax()) > 0) {
                    throw limit("UPI payments can be up to " + Money.format(limits.upiMax()) + " each.");
                }
            }
            default -> throw new IllegalArgumentException(mode);
        }
    }

    /** Makes the payment. Runs in the idempotent action's transaction; {@code req} is from {@link #validate}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public MoneyMovement transfer(String userId, TransferRequest req) {
        User customer = ledger.lockCustomer(userId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return "UPI".equals(req.mode()) ? upi(customer, req, now) : bank(customer, req, now);
    }

    private MoneyMovement bank(User customer, TransferRequest req, Instant now) {
        String userId = customer.getId();
        Payee payee = payees.forTransfer(userId, req.payeeId());
        outbound.check(customer, req.amount(), payee.getCreatedAt());
        Posted posted = ledger.debit(Posting.of(userId, req.fromAccountId(), req.amount(), EntryKind.TRANSFER)
                .title(payee.getName())
                .subtitle(req.note() != null ? req.note() : req.mode() + " transfer · " + payee.getBank())
                .category("transfers")
                .mode(req.mode())
                .note(req.note())
                .relatedId(payee.getId())
                .build());
        payee.markPaid(now);
        finish(userId, req, posted, payee.getName(),
                "payee=" + payee.getId() + " ifsc=" + payee.getIfsc() + " to=" + Masking.accountNumber(payee.getAccountNumber()));
        return posted.view();
    }

    private MoneyMovement upi(User customer, TransferRequest req, Instant now) {
        String userId = customer.getId();
        BigDecimal today = ledger.debitedSince(userId, EntryKind.TRANSFER, "UPI", ledger.startOfToday());
        if (today.add(req.amount()).compareTo(limits.upiDaily()) > 0) {
            BigDecimal left = limits.upiDaily().subtract(today).max(BigDecimal.ZERO);
            throw ApiException.rule("DAILY_LIMIT", "UPI payments can total " + Money.format(limits.upiDaily())
                    + " a day" + (left.signum() > 0 ? "; " + Money.format(left) + " left today." : ". Try again tomorrow."));
        }
        outbound.check(customer, req.amount(), null);
        Posted posted = ledger.debit(Posting.of(userId, req.fromAccountId(), req.amount(), EntryKind.TRANSFER)
                .title(req.payeeName())
                .subtitle(req.note() != null ? req.note() : "UPI transfer · " + req.upiId())
                .category("transfers")
                .mode("UPI")
                .note(req.note())
                .build());
        rememberContact(userId, req.payeeName(), req.upiId(), now);
        finish(userId, req, posted, req.payeeName(), "upi=" + req.upiId());
        return posted.view();
    }

    /** Adds or refreshes the UPI contact. Never fails the payment: past the cap it just isn't saved. */
    private void rememberContact(String userId, String name, String upiId, Instant now) {
        contacts.findByUserIdAndUpiId(userId, upiId).ifPresentOrElse(c -> c.paid(now), () -> {
            if (contacts.countByUserId(userId) < MAX_UPI_CONTACTS) {
                contacts.save(new UpiContact(Ids.newId(Ids.UPI_CONTACT), userId, name, upiId,
                        UpiContact.hueFor(upiId), now, now));
            }
        });
    }

    private void finish(String userId, TransferRequest req, Posted posted, String payeeName, String details) {
        String ref = posted.entry().getReference();
        events.publishEvent(new CustomerAlert(userId, "debit",
                Money.format(req.amount()) + " sent to " + payeeName, req.mode() + " · Ref " + ref, "/app/accounts"));
        audit.record(AuditActions.TRANSFER, AuditService.SUCCESS, userId,
                "txn=" + posted.entry().getId() + " mode=" + req.mode() + " amount=" + req.amount().toPlainString()
                        + " from=" + posted.account().masked() + " " + details);
    }

    @Transactional(readOnly = true)
    public List<UpiContactView> contacts(String userId) {
        return contacts.listFor(userId).stream().map(UpiContactView::of).toList();
    }

    private static ApiException limit(String message) {
        return ApiException.rule("LIMIT_EXCEEDED", message);
    }
}
