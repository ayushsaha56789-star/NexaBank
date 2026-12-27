package com.nexabank.cards;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.cards.CardRules.Controls;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.security.CryptoService;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Changes to a card from the Cards page: freezing, the four controls, the daily limit, seeing
 * the full number, blocking and activating the replacement.
 *
 * <p>Every lookup is by card id and the caller's user id, so another customer's card is simply
 * "not found". A change takes the card's row lock, so two tabs can't interleave. Reveal and block
 * need a PIN step-up, which the controller spends before calling in. A change that loosens the
 * card's controls needs one too ({@link CardRules#loosens}); whether it does is decided here,
 * under the lock, so the token is spent only then.
 */
@Service
public class CardService {

    /** New cards are dated in India time. */
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private final CardRepository cards;
    private final CardPans pans;
    private final CryptoService crypto;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final RandomGenerator random;

    @Autowired
    public CardService(CardRepository cards, CardPans pans, CryptoService crypto, AuditService audit,
            ApplicationEventPublisher events, Clock clock) {
        this(cards, pans, crypto, audit, events, clock, new SecureRandom());
    }

    CardService(CardRepository cards, CardPans pans, CryptoService crypto, AuditService audit,
            ApplicationEventPublisher events, Clock clock, RandomGenerator random) {
        this.cards = cards;
        this.pans = pans;
        this.crypto = crypto;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
        this.random = random;
    }

    /** The customer's cards in the order they were issued, as the app lists them. */
    @Transactional(readOnly = true)
    public List<CardView> list(String userId) {
        return cards.findByUserIdOrderByCreatedAtAscIdAsc(userId).stream().map(CardView::of).toList();
    }

    /**
     * {@code PATCH /cards/{id}}. The app sends the card's whole state on every change, so only what
     * differs from the stored card is checked and saved; a field left out keeps its value.
     *
     * @param stepUp spends the caller's CARD_CONTROLS token, or throws; run only when the change
     *     loosens the card, after the change has been checked
     */
    @Transactional
    public CardView update(String userId, String cardId, CardUpdate body, Runnable stepUp) {
        if (body == null) {
            throw ApiException.badRequest("VALIDATION_FAILED", "Send the card settings to change.");
        }
        Card card = lock(userId, cardId);
        CardRules.updateProblem(card.getStatus()).ifPresent(m -> {
            throw ApiException.rule("CARD_BLOCKED", m);
        });

        Controls before = card.controls();
        boolean frozen = body.frozen() == null ? card.isFrozen() : body.frozen();
        Controls controls = body.controls() == null ? before : body.controls().over(before);
        BigDecimal dailyLimit = body.dailyLimit() == null ? card.getDailyLimit() : body.dailyLimit();

        boolean limitChanged = dailyLimit.compareTo(card.getDailyLimit()) != 0;
        if (limitChanged) {
            CardRules.dailyLimitProblem(card.getKind(), card.getCreditLimit(), dailyLimit).ifPresent(m -> {
                throw ApiException.invalidField("dailyLimit", m);
            });
        }
        boolean controlsChanged = !controls.equals(before);
        if (controlsChanged) {
            CardRules.controlsProblem(card.getKind(), controls).ifPresent(m -> {
                throw ApiException.invalidField("controls", m);
            });
        }
        boolean frozenChanged = frozen != card.isFrozen();
        if (!frozenChanged && !controlsChanged && !limitChanged) {
            return CardView.of(card);
        }
        if (CardRules.loosens(card.isFrozen(), frozen, before, controls, card.getDailyLimit(), dailyLimit)) {
            stepUp.run();
        }

        Instant now = clock.instant();
        List<String> changes = new ArrayList<>();
        if (frozenChanged) {
            card.setFrozen(frozen, now);
            changes.add(frozen ? "frozen" : "unfrozen");
        }
        if (controlsChanged) {
            card.setControls(controls, now);
            changes.add("controls " + describe(before) + " -> " + describe(controls));
        }
        if (limitChanged) {
            changes.add("daily limit " + card.getDailyLimit().toPlainString() + " -> " + dailyLimit.toPlainString());
            card.setDailyLimit(dailyLimit, now);
        }
        audit.record(AuditActions.CARD_UPDATE, AuditService.SUCCESS, userId, subject(card) + ": " + String.join(", ", changes));
        if (frozenChanged && frozen) {
            publish(CardAlerts.frozen(card));
        }
        if (controls.international() && !before.international()) {
            publish(CardAlerts.internationalOn(card));
        }
        return CardView.of(card);
    }

    /** {@code POST /cards/{id}/reveal}: the full number, the CVV and the expiry, after a PIN step-up. */
    @Transactional
    public CardSecretsView reveal(String userId, String cardId) {
        Card card = cards.findByIdAndUserId(cardId, userId).orElseThrow(() -> ApiException.notFound("Card"));
        CardRules.updateProblem(card.getStatus()).ifPresent(m -> {
            throw ApiException.rule("CARD_BLOCKED", m);
        });
        audit.record(AuditActions.CARD_REVEAL, AuditService.SUCCESS, userId, subject(card));
        String pan = pans.reveal(card);
        return new CardSecretsView(pan, crypto.cvv(pan, card.getExpiry()), card.getExpiry());
    }

    /**
     * Checks a block reason before the controller spends the customer's step-up token on it, so a
     * mistyped request doesn't cost them a PIN entry.
     */
    public static void requireBlockReason(String reason) {
        CardRules.blockProblem(Card.ACTIVE, reason).ifPresent(m -> {
            throw ApiException.invalidField("reason", m);
        });
    }

    /** {@code POST /cards/{id}/block}: blocked for good, after a PIN step-up. */
    @Transactional
    public CardView block(String userId, String cardId, String reason) {
        requireBlockReason(reason);
        Card card = lock(userId, cardId);
        CardRules.blockProblem(card.getStatus(), reason).ifPresent(m -> {
            throw ApiException.rule("CARD_BLOCKED", m);
        });
        card.block(reason, clock.instant());
        audit.record(AuditActions.CARD_BLOCK, AuditService.SUCCESS, userId, subject(card) + ": " + reason);
        publish(CardAlerts.blocked(card, reason));
        return CardView.of(card);
    }

    /**
     * {@code POST /cards/{id}/replace}: the blocked card is replaced in place by a new number
     * (new last four digits) and expiry, issued today; what is owed and the points carry over.
     */
    @Transactional
    public CardView replace(String userId, String cardId) {
        Card card = lock(userId, cardId);
        CardRules.replaceProblem(card.getStatus()).ifPresent(m -> {
            throw ApiException.rule("CARD_NOT_BLOCKED", m);
        });
        Instant now = clock.instant();
        String oldLast4 = card.getLast4();
        String pan = CardNumbers.newPan(card.getNetwork(), CardNumbers.newLast4(random, oldLast4), random);
        card.replace(pans.seal(card.getId(), pan), CardNumbers.expiry(LocalDate.ofInstant(now, ZONE)), now);
        audit.record(AuditActions.CARD_REPLACE, AuditService.SUCCESS, userId, subject(card) + ", replaces ••" + oldLast4);
        publish(CardAlerts.replaced(card, oldLast4));
        return CardView.of(card);
    }

    private Card lock(String userId, String cardId) {
        if (cardId == null || cardId.isBlank()) {
            throw ApiException.notFound("Card");
        }
        return cards.lockByIdAndUserId(cardId, userId).orElseThrow(() -> ApiException.notFound("Card"));
    }

    private void publish(CustomerAlert alert) {
        events.publishEvent(alert);
    }

    /** Ids and the last four digits only, never the number. */
    private static String subject(Card card) {
        return "card " + card.getId() + " ••" + card.getLast4();
    }

    private static String describe(Controls c) {
        return "online=" + c.online() + " international=" + c.international() + " contactless=" + c.contactless()
                + " atm=" + c.atm();
    }

    /** The body of {@code PATCH /cards/{id}}. */
    public record CardUpdate(Boolean frozen, ControlsUpdate controls, BigDecimal dailyLimit) {
    }

    /** The card's switches as the app sends them; a switch left out keeps its value. */
    public record ControlsUpdate(Boolean online, Boolean international, Boolean contactless, Boolean atm) {

        Controls over(Controls current) {
            Objects.requireNonNull(current, "current");
            return new Controls(online == null ? current.online() : online,
                    international == null ? current.international() : international,
                    contactless == null ? current.contactless() : contactless,
                    atm == null ? current.atm() : atm);
        }
    }

    /** The body of {@code POST /cards/{id}/block}. */
    public record BlockRequest(String reason) {
    }
}
