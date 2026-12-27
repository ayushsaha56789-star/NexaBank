package com.nexabank.bills;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.cards.Card;
import com.nexabank.cards.CardRepository;
import com.nexabank.common.ApiException;
import com.nexabank.config.NexaProperties;
import com.nexabank.ledger.LedgerService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saving billers and changing them: the Bills page's "Add biller" form, the AutoPay switch and
 * the prepaid recharge, which saves the number as a mobile biller first. Paying a bill is
 * {@link BillPaymentService}.
 *
 * <p>The checks and messages are the app's ({@link BillQuotes}). The first bill is worked out
 * here, so what the app posts as {@code amountDue} and {@code dueDate} is ignored.
 *
 * <p>As with payees, a customer can save only {@code new-payees-per-window} billers in
 * {@code new-payee-window} ({@code BILLER_LIMIT}), so a taken-over session can't add a run of
 * new billers to pay out through. A biller for one of the customer's own cards doesn't count.
 */
@Service
public class BillerService {

    /** Far more than anyone needs; it keeps one account from filling the table. */
    static final int MAX_BILLERS = 50;

    private final BillerRepository billers;
    private final CardRepository cards;
    private final LedgerService ledger;
    private final NexaProperties.Limits limits;
    private final AuditService audit;
    private final Clock clock;

    public BillerService(BillerRepository billers, CardRepository cards, LedgerService ledger, NexaProperties props,
            AuditService audit, Clock clock) {
        this.billers = billers;
        this.cards = cards;
        this.ledger = ledger;
        this.limits = props.limits();
        this.audit = audit;
        this.clock = clock;
    }

    /** Newest first, as the app lists them. */
    @Transactional(readOnly = true)
    public List<BillerView> list(String userId) {
        return billers.findByUserIdOrderByCreatedAtDescIdDesc(userId).stream().map(BillerView::of).toList();
    }

    /** {@code POST /billers}. */
    @Transactional
    public BillerView add(String userId, NewBiller body) {
        if (body == null) {
            throw ApiException.invalidField("category", "Choose a bill category.");
        }
        String category = body.category();
        BillQuotes.providerProblem(category, body.provider()).ifPresent(m -> {
            throw ApiException.invalidField(BillQuotes.category(category).isEmpty() ? "category" : "provider", m);
        });
        BillQuotes.consumerProblem(category, body.consumerNumber()).ifPresent(m -> {
            throw ApiException.invalidField("consumerNumber", m);
        });
        BillQuotes.nicknameProblem(body.nickname()).ifPresent(m -> {
            throw ApiException.invalidField("nickname", m);
        });
        String provider = body.provider();
        String consumer = BillQuotes.normalizeConsumer(body.consumerNumber());
        ledger.lockCustomer(userId); // serializes the limit and duplicate checks for this customer
        boolean saved = billers.findByUserIdAndCategoryAndProvider(userId, category, provider).stream()
                .anyMatch(b -> BillQuotes.sameConsumer(b.getConsumerNumber(), consumer));
        if (saved) {
            throw ApiException.conflict("BILLER_EXISTS", BillQuotes.DUPLICATE);
        }
        if (billers.countByUserId(userId) >= MAX_BILLERS) {
            throw ApiException.rule("TOO_MANY_BILLERS", "You can save up to " + MAX_BILLERS + " billers.");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Optional<Card> ownCard = ownCard(userId, category, provider, consumer);
        if (ownCard.isEmpty() && billers.countAddedSince(userId, now.minus(limits.newPayeeWindow()))
                >= limits.newPayeesPerWindow()) {
            throw ApiException.rule("BILLER_LIMIT", "You can add up to " + limits.newPayeesPerWindow()
                    + " billers in " + limits.newPayeeWindow().toHours() + " hours. Try again later.");
        }

        Biller biller = new Biller(userId, category, provider, consumer,
                BillQuotes.nicknameOrDefault(body.nickname(), category, provider),
                BillQuotes.firstBillAmount(category, consumer), BillQuotes.firstDueDate(now), Biller.DUE,
                Boolean.TRUE.equals(body.autopay()), now);
        // A biller for one of the customer's own credit cards shows that card's bill, not a made-up one.
        ownCard.ifPresent(card -> biller.followCard(card.getUsed(), card.getDueDate(), now));
        try {
            billers.saveAndFlush(biller);
        } catch (DataIntegrityViolationException e) {
            // Saved a moment ago from another tab.
            throw ApiException.conflict("BILLER_EXISTS", BillQuotes.DUPLICATE);
        }
        audit.record(AuditActions.BILLER_ADD, AuditService.SUCCESS, userId,
                "biller " + biller.getId() + " " + category + " " + provider);
        return BillerView.of(biller);
    }

    /** {@code PUT /billers/{id}}: the nickname and AutoPay; a field left out keeps its value. */
    @Transactional
    public BillerView edit(String userId, String billerId, BillerEdit body) {
        if (billerId == null || billerId.isBlank()) {
            throw ApiException.notFound("Biller");
        }
        Biller biller = billers.lockByIdAndUserId(billerId, userId).orElseThrow(() -> ApiException.notFound("Biller"));
        String nickname = biller.getNickname();
        if (body != null && body.nickname() != null) {
            String wanted = BillQuotes.nicknameOrDefault(body.nickname(), biller.getCategory(), biller.getProvider());
            // A stored nickname is kept as it is, even one longer than the form allows today.
            if (!wanted.equals(nickname)) {
                BillQuotes.nicknameProblem(wanted).ifPresent(m -> {
                    throw ApiException.invalidField("nickname", m);
                });
                nickname = wanted;
            }
        }
        boolean autopay = body == null || body.autopay() == null ? biller.isAutopay() : body.autopay();
        if (nickname.equals(biller.getNickname()) && autopay == biller.isAutopay()) {
            return BillerView.of(biller);
        }
        String details = "biller " + biller.getId() + (autopay != biller.isAutopay() ? ", autopay " + (autopay ? "on" : "off") : "")
                + (nickname.equals(biller.getNickname()) ? "" : ", nickname changed");
        biller.edit(nickname, autopay, clock.instant());
        audit.record(AuditActions.BILLER_UPDATE, AuditService.SUCCESS, userId, details);
        return BillerView.of(biller);
    }

    /** The customer's own credit card a "credit-card" biller is for ({@link CardBillers#isFor}). */
    private Optional<Card> ownCard(String userId, String category, String provider, String consumer) {
        if (!CardBillers.CATEGORY.equals(category)) {
            return Optional.empty();
        }
        return cards.lockCreditCardsEndingIn(userId, consumer).stream()
                .filter(c -> CardBillers.isFor(category, provider, consumer, c))
                .findFirst();
    }

    /** The body of {@code POST /billers}. Any amount or due date the app sends is ignored. */
    public record NewBiller(String category, String provider, String consumerNumber, String nickname, Boolean autopay) {
    }

    /** The body of {@code PUT /billers/{id}}. */
    public record BillerEdit(String nickname, Boolean autopay) {
    }
}
