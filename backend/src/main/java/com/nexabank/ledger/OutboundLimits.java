package com.nexabank.ledger;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.auth.User;
import com.nexabank.common.ApiException;
import com.nexabank.common.Money;
import com.nexabank.config.NexaProperties;

/**
 * The customer-wide limits on money leaving the bank, shared by every way it can leave
 * (transfers of every mode, bill payments). They bound what someone who has taken over a
 * session can send, whichever route they use:
 * <ol>
 *   <li>after the MPIN is reset with the password, at most {@code mpin-reset-total} in all for
 *       {@code mpin-reset-window} ({@code MPIN_RESET_LIMIT});
 *   <li>payees and billers saved in the last {@code new-payee-window} can receive
 *       {@code new-payee-total} between them, so adding many new ones doesn't multiply it
 *       ({@code NEW_PAYEE_LIMIT});
 *   <li>at most {@code daily-outbound} a day, IST ({@code DAILY_LIMIT}).
 * </ol>
 * Per-mode limits (IMPS, NEFT, RTGS, UPI per payment and per day) are checked by the payment
 * itself. A payment that stays in the bank (to the customer's own NexaBank card, a goal, a
 * deposit) is not checked here and doesn't count.
 */
@Service
public class OutboundLimits {

    private final LedgerService ledger;
    private final NexaProperties.Limits limits;
    private final Clock clock;

    public OutboundLimits(LedgerService ledger, NexaProperties props, Clock clock) {
        this.ledger = ledger;
        this.limits = props.limits();
        this.clock = clock;
    }

    /**
     * Checks one payment out. Call with the user {@link LedgerService#lockCustomer} returned,
     * before the debit, so two payments at once can't both fit a limit only one of them fits.
     *
     * @param recipientAddedAt when the payee or biller was saved; null when the payment has no
     *     saved recipient (UPI to an id)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void check(User customer, BigDecimal amount, Instant recipientAddedAt) {
        String userId = customer.getId();
        Instant now = clock.instant();

        Instant resetAt = customer.getMpinResetAt();
        if (resetAt != null && now.isBefore(resetAt.plus(limits.mpinResetWindow()))) {
            BigDecimal sent = ledger.outboundSince(userId, resetAt);
            refuseOver(sent, amount, limits.mpinResetTotal(), "MPIN_RESET_LIMIT",
                    "For " + hours(limits.mpinResetWindow()) + " after an MPIN reset, payments out of NexaBank can total "
                            + Money.format(limits.mpinResetTotal()));
        }

        Instant newSince = now.minus(limits.newPayeeWindow());
        if (recipientAddedAt != null && !recipientAddedAt.isBefore(newSince)) {
            BigDecimal sent = ledger.outboundToRecipientsAddedSince(userId, newSince);
            refuseOver(sent, amount, limits.newPayeeTotal(), "NEW_PAYEE_LIMIT",
                    "Payees and billers added in the last " + hours(limits.newPayeeWindow())
                            + " can receive up to " + Money.format(limits.newPayeeTotal()) + " in total");
        }

        BigDecimal today = ledger.outboundSince(userId, ledger.startOfToday());
        if (today.add(amount).compareTo(limits.dailyOutbound()) > 0) {
            BigDecimal left = limits.dailyOutbound().subtract(today).max(BigDecimal.ZERO);
            throw ApiException.rule("DAILY_LIMIT", "Payments out of NexaBank can total "
                    + Money.format(limits.dailyOutbound()) + " a day"
                    + (left.signum() > 0 ? "; " + Money.format(left) + " left today." : ". Try again tomorrow."));
        }
    }

    private static void refuseOver(BigDecimal sent, BigDecimal amount, BigDecimal cap, String code, String rule) {
        if (sent.add(amount).compareTo(cap) > 0) {
            BigDecimal left = cap.subtract(sent).max(BigDecimal.ZERO);
            throw ApiException.rule(code, rule + (left.signum() > 0 ? " (" + Money.format(left) + " left)." : "."));
        }
    }

    private static String hours(Duration d) {
        long h = d.toHours();
        return h == 1 ? "hour" : h + " hours";
    }
}
