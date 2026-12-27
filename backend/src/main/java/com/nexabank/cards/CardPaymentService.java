package com.nexabank.cards;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.bills.Biller;
import com.nexabank.bills.BillerRepository;
import com.nexabank.bills.BillerView;
import com.nexabank.bills.CardBillers;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import com.nexabank.ledger.AccountView;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerService;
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
 * Paying a credit card's bill from the Cards page, and turning its reward points into statement
 * credit. Both run inside an idempotent action's transaction.
 *
 * <p>The card's biller on the Bills page ({@link CardBillers}) follows the card: a payment makes
 * one if the customer has none, as the mock does, and both a payment and a redemption leave it
 * showing what is still owed.
 */
@Service
public class CardPaymentService {

    /** The Bills page's cap; a card's biller is not made past it (the payment still goes through). */
    static final int MAX_BILLERS = 50;

    private final LedgerService ledger;
    private final CardRepository cards;
    private final BillerRepository billers;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public CardPaymentService(LedgerService ledger, CardRepository cards, BillerRepository billers, AuditService audit,
            ApplicationEventPublisher events, Clock clock) {
        this.ledger = ledger;
        this.cards = cards;
        this.billers = billers;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /** The body of {@code POST /cards/{id}/pay}. */
    public record PayRequest(BigDecimal amount, String fromAccountId) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CardPaid(TransactionView transaction, AccountView account, CardView card, BillerView biller) {
    }

    /** {@code value} is the statement credit in rupees; {@code points} what was spent. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Redeemed(CardView card, BigDecimal value, int points, BillerView biller) {
    }

    /** The amount's shape, before the step-up token is spent; the amount comes back at two decimals. */
    public PayRequest validate(PayRequest raw) {
        PayRequest r = raw == null ? new PayRequest(null, null) : raw;
        BigDecimal amount = Money.requireAmount(r.amount(), Money.COLUMN_MAX);
        if (r.fromAccountId() == null || r.fromAccountId().isBlank()) {
            throw ApiException.invalidField("fromAccountId", "Choose the account to pay from.");
        }
        return new PayRequest(amount, r.fromAccountId().strip());
    }

    /**
     * {@code POST /cards/{id}/pay}: up to what is owed, from a savings, salary or current account.
     * A blocked card's bill can still be paid.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CardPaid pay(String userId, String cardId, PayRequest req) {
        ledger.lockCustomer(userId);
        Card card = lock(userId, cardId);
        BigDecimal amount = req.amount();
        CardRules.paymentProblem(card.getKind(), amount, card.getUsed()).ifPresent(m -> {
            throw ApiException.rule("CARD_AMOUNT", m);
        });

        Instant now = clock.instant();
        Optional<Biller> found = CardBillers.lockFor(billers, card);
        // Written as a payment to the card's biller, as the mock writes it.
        String nickname = found.map(Biller::getNickname).orElseGet(() -> CardBillers.nickname(card));
        Posted posted = ledger.debit(Posting.of(userId, req.fromAccountId(), amount, EntryKind.CARD_PAYMENT)
                .title(card.getName())
                .subtitle(nickname + " · Bill payment")
                .category("bills")
                .mode("UPI")
                .relatedId(card.getId())
                .build());

        card.applyPayment(CardRules.pay(card.getUsed(), card.getMinDue(), amount), now);
        Biller biller = found.orElse(null);
        if (biller != null) {
            biller.followCard(card.getUsed(), card.getDueDate(), now);
        } else if (billers.countByUserId(userId) < MAX_BILLERS) {
            biller = billers.save(CardBillers.newFor(card, now));
        }

        String ref = posted.entry().getReference();
        events.publishEvent(new CustomerAlert(userId, "debit", card.getName() + " bill paid",
                Money.format(amount) + " · Ref " + ref, "/app/cards"));
        audit.record(AuditActions.CARD_PAYMENT, AuditService.SUCCESS, userId, "txn=" + posted.entry().getId() + " card="
                + card.getId() + " ••" + card.getLast4() + " amount=" + amount.toPlainString() + " from="
                + posted.account().masked());
        var view = posted.view();
        return new CardPaid(view.transaction(), view.account(), CardView.of(card),
                biller == null ? null : BillerView.of(biller));
    }

    /**
     * {@code POST /cards/{id}/redeem}: every point, at ₹0.25 each rounded down to whole rupees,
     * off what is owed. No money moves between accounts, so there is no ledger entry.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Redeemed redeem(String userId, String cardId) {
        ledger.lockCustomer(userId);
        Card card = lock(userId, cardId);
        CardRules.redeemProblem(card.getKind(), card.getRewardPoints()).ifPresent(m -> {
            throw ApiException.rule("NOT_ENOUGH_POINTS", m);
        });
        Instant now = clock.instant();
        CardRules.Redemption r = CardRules.redeem(card.getRewardPoints(), card.getUsed());
        card.applyRedemption(r, now);
        Biller biller = CardBillers.lockFor(billers, card).orElse(null);
        if (biller != null) {
            biller.followCard(card.getUsed(), card.getDueDate(), now);
        }
        events.publishEvent(CardAlerts.redeemed(card, r.value()));
        audit.record(AuditActions.CARD_REDEEM, AuditService.SUCCESS, userId, "card " + card.getId() + " ••" + card.getLast4()
                + ": " + r.points() + " points, credit " + r.value().toPlainString());
        return new Redeemed(CardView.of(card), r.value(), r.points(), biller == null ? null : BillerView.of(biller));
    }

    private Card lock(String userId, String cardId) {
        if (cardId == null || cardId.isBlank()) {
            throw ApiException.notFound("Card");
        }
        return cards.lockByIdAndUserId(cardId, userId).orElseThrow(() -> ApiException.notFound("Card"));
    }
}
