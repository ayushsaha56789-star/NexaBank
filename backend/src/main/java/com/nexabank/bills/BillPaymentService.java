package com.nexabank.bills;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.auth.User;
import com.nexabank.cards.Card;
import com.nexabank.cards.CardRepository;
import com.nexabank.cards.CardRules;
import com.nexabank.cards.CardView;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import com.nexabank.ledger.AccountView;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.OutboundLimits;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
import com.nexabank.ledger.TransactionView;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paying a saved bill from the Bills page, including a prepaid recharge (a mobile biller paid at
 * the plan's price).
 *
 * <p>The money leaves as the mock wrote it: the provider as the title, "{nickname} · Bill
 * payment" below it, category bills, mode UPI. A bill with a fixed amount is paid in full; a
 * credit card, FASTag or mobile bill, or one with nothing due, takes any amount up to the
 * per-payment limit ({@link BillQuotes#paymentProblem}).
 *
 * <p>A credit-card biller for one of the customer's own cards pays that card: what is owed and
 * the minimum due go down, and the biller keeps showing the card's bill. The mock only marked
 * the bill paid and left the card as it was.
 *
 * <p>Any other bill payment leaves the bank, so it counts against the customer-wide limits on
 * money out ({@link OutboundLimits}): the daily total, the total for billers and payees saved in
 * the last day, and the total after an MPIN reset. Paying one of the customer's own cards stays
 * in the bank and is not checked.
 */
@Service
public class BillPaymentService {

    private final LedgerService ledger;
    private final OutboundLimits outbound;
    private final BillerRepository billers;
    private final CardRepository cards;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public BillPaymentService(LedgerService ledger, OutboundLimits outbound, BillerRepository billers,
            CardRepository cards, AuditService audit, ApplicationEventPublisher events, Clock clock) {
        this.ledger = ledger;
        this.outbound = outbound;
        this.billers = billers;
        this.cards = cards;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /** The body of {@code POST /bills/{id}/pay}. */
    public record PayRequest(BigDecimal amount, String fromAccountId) {
    }

    /** The movement, the biller after it and, for one of the customer's own cards, the card. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BillPaid(TransactionView transaction, AccountView account, BillerView biller, CardView card) {
    }

    /**
     * Checks what can be checked without the biller, before the step-up token is spent; returns
     * the request with the amount at two decimals, for the idempotency fingerprint.
     */
    public PayRequest validate(PayRequest raw) {
        PayRequest r = raw == null ? new PayRequest(null, null) : raw;
        BigDecimal amount = Money.requireAmount(r.amount(), Money.COLUMN_MAX);
        if (amount.compareTo(BillQuotes.MAX_PAYMENT) > 0) {
            throw ApiException.invalidField("amount", "Bill payments are limited to ₹2,00,000 per transaction.");
        }
        if (r.fromAccountId() == null || r.fromAccountId().isBlank()) {
            throw ApiException.invalidField("fromAccountId", "Choose the account to pay from.");
        }
        return new PayRequest(amount, r.fromAccountId().strip());
    }

    /** {@code POST /bills/{id}/pay}, inside the idempotent action's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BillPaid pay(String userId, String billerId, PayRequest req) {
        User customer = ledger.lockCustomer(userId);
        Biller biller = lockBiller(userId, billerId);
        BigDecimal amount = req.amount();
        BillQuotes.paymentProblem(biller.getCategory(), biller.getAmountDue(), amount).ifPresent(m -> {
            throw ApiException.rule("BILL_AMOUNT", m);
        });
        Optional<Card> card = ownCard(userId, biller);
        card.ifPresent(c -> CardRules.paymentProblem(c.getKind(), amount, c.getUsed()).ifPresent(m -> {
            throw ApiException.rule("CARD_AMOUNT", m);
        }));
        if (card.isEmpty()) {
            outbound.check(customer, amount, biller.getCreatedAt());
        }

        Posted posted = ledger.debit(Posting.of(userId, req.fromAccountId(), amount, EntryKind.BILL_PAYMENT)
                .title(biller.getProvider())
                .subtitle(biller.getNickname() + " · Bill payment")
                .category("bills")
                .mode("UPI")
                .relatedId(biller.getId())
                .build());

        Instant now = clock.instant();
        if (card.isPresent()) {
            Card c = card.get();
            c.applyPayment(CardRules.pay(c.getUsed(), c.getMinDue(), amount), now);
            biller.followCard(c.getUsed(), c.getDueDate(), now);
        } else {
            biller.markPaid(now);
        }

        String ref = posted.entry().getReference();
        events.publishEvent(new CustomerAlert(userId, "debit", biller.getProvider() + " bill paid",
                Money.format(amount) + " · Ref " + ref, "/app/bills"));
        audit.record(AuditActions.BILL_PAYMENT, AuditService.SUCCESS, userId, "txn=" + posted.entry().getId() + " biller="
                + biller.getId() + " amount=" + amount.toPlainString() + " from=" + posted.account().masked()
                + card.map(c -> " card=" + c.getId()).orElse(""));
        var view = posted.view();
        return new BillPaid(view.transaction(), view.account(), BillerView.of(biller), card.map(CardView::of).orElse(null));
    }

    private Biller lockBiller(String userId, String billerId) {
        if (billerId == null || billerId.isBlank()) {
            throw ApiException.notFound("Biller");
        }
        return billers.lockByIdAndUserId(billerId, userId).orElseThrow(() -> ApiException.notFound("Biller"));
    }

    /** The customer's own credit card this biller is for, locked. */
    private Optional<Card> ownCard(String userId, Biller biller) {
        if (!CardBillers.CATEGORY.equals(biller.getCategory())) {
            return Optional.empty();
        }
        return cards.lockCreditCardsEndingIn(userId, biller.getConsumerNumber()).stream()
                .filter(c -> CardBillers.isFor(biller.getCategory(), biller.getProvider(), biller.getConsumerNumber(), c))
                .findFirst();
    }
}
