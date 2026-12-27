package com.nexabank.goals;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Money;
import com.nexabank.ledger.AccountView;
import com.nexabank.ledger.EntryKind;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.MoneyMovement;
import com.nexabank.ledger.Posted;
import com.nexabank.ledger.Posting;
import com.nexabank.ledger.TransactionView;
import java.math.BigDecimal;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Money in and out of savings goals: moving money into a goal, and closing a goal, which moves
 * what it holds back to an account. Both run inside an idempotent action's transaction.
 *
 * <p>A goal's money is held by the bank, not in one of the customer's accounts, so funding is a
 * debit with nothing credited and closing is a credit with nothing debited, as in the mock.
 */
@Service
public class GoalMoneyService {

    private final LedgerService ledger;
    private final SavingsGoalRepository goals;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public GoalMoneyService(LedgerService ledger, SavingsGoalRepository goals, AuditService audit,
            ApplicationEventPublisher events, Clock clock) {
        this.ledger = ledger;
        this.goals = goals;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /** The body of {@code POST /goals/{id}/fund}. */
    public record FundRequest(BigDecimal amount, String fromAccountId) {
    }

    public record GoalFunded(TransactionView transaction, AccountView account, SavingsGoalView goal) {
    }

    /** What closing a goal sends back. {@code refund} is null when the goal held nothing. */
    public record GoalClosed(MoneyMovement refund) {
    }

    /** The account a closed goal's money goes back to; blank is none. */
    public record CloseRequest(String refundTo) {
    }

    /** The amount's shape and the per-move cap, before the goal is read; the amount comes back at two decimals. */
    public FundRequest validate(FundRequest raw) {
        FundRequest r = raw == null ? new FundRequest(null, null) : raw;
        BigDecimal amount = Money.requireAmount(r.amount(), Money.COLUMN_MAX);
        if (amount.compareTo(GoalRules.FUND_MAX) > 0) {
            throw ApiException.invalidField("amount", "You can move up to " + GoalRules.inr(GoalRules.FUND_MAX) + " at a time.");
        }
        if (r.fromAccountId() == null || r.fromAccountId().isBlank()) {
            throw ApiException.invalidField("fromAccountId", "Choose the account to pay from.");
        }
        return new FundRequest(amount, r.fromAccountId().strip());
    }

    public static CloseRequest closeRequest(String refundTo) {
        return new CloseRequest(refundTo == null || refundTo.isBlank() ? null : refundTo.strip());
    }

    /** {@code POST /goals/{id}/fund}: up to what is left to reach the target. */
    @Transactional(propagation = Propagation.MANDATORY)
    public GoalFunded fund(String userId, String goalId, FundRequest req) {
        ledger.lockCustomer(userId);
        SavingsGoal goal = lock(userId, goalId);
        BigDecimal amount = req.amount();
        GoalRules.fundProblem(amount, goal.getSaved(), goal.getTarget()).ifPresent(m -> {
            throw ApiException.rule("GOAL_AMOUNT", m);
        });
        Posted posted = ledger.debit(Posting.of(userId, req.fromAccountId(), amount, EntryKind.GOAL_FUNDING)
                .title(goal.getName())
                .subtitle(GoalRules.FUND_SUBTITLE)
                .category(GoalRules.FUND_CATEGORY)
                .mode(GoalRules.FUND_MODE)
                .relatedId(goal.getId())
                .build());
        goal.addToSaved(amount, clock.instant());
        audit.record(AuditActions.GOAL_FUNDING, AuditService.SUCCESS, userId, "txn=" + posted.entry().getId() + " goal=" + goal.getId()
                + " amount=" + amount.toPlainString() + " from=" + posted.account().masked());
        var view = posted.view();
        return new GoalFunded(view.transaction(), view.account(), SavingsGoalView.of(goal));
    }

    /**
     * {@code DELETE /goals/{id}}: a goal holding money needs an account to move it back to
     * ({@link GoalRules#deleteProblem}); an empty goal is just deleted.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public GoalClosed close(String userId, String goalId, CloseRequest req) {
        ledger.lockCustomer(userId);
        SavingsGoal goal = lock(userId, goalId);
        BigDecimal saved = goal.getSaved();
        GoalRules.deleteProblem(saved, req.refundTo()).ifPresent(m -> {
            throw ApiException.invalidField("refundTo", m);
        });
        MoneyMovement refund = null;
        String details = "goal " + goal.getId();
        if (saved.signum() > 0) {
            Posted posted = ledger.credit(Posting.of(userId, req.refundTo(), saved, EntryKind.GOAL_REFUND)
                    .title(GoalRules.REFUND_TITLE)
                    .subtitle(GoalRules.refundSubtitle(goal.getName()))
                    .category(GoalRules.REFUND_CATEGORY)
                    .mode(GoalRules.REFUND_MODE)
                    .relatedId(goal.getId())
                    .build());
            refund = posted.view();
            events.publishEvent(new CustomerAlert(userId, "credit", Money.format(saved) + " added",
                    "Credited to " + posted.account().getName() + " from goal “" + goal.getName() + "”.", "/app/accounts"));
            details += ", txn=" + posted.entry().getId() + " refund=" + saved.toPlainString() + " to="
                    + posted.account().masked();
        }
        goals.delete(goal);
        audit.record(AuditActions.GOAL_DELETE, AuditService.SUCCESS, userId, details);
        return new GoalClosed(refund);
    }

    private SavingsGoal lock(String userId, String goalId) {
        if (goalId == null || goalId.isBlank()) {
            throw ApiException.notFound("Goal");
        }
        return goals.lockByIdAndUserId(goalId, userId).orElseThrow(() -> ApiException.notFound("Goal"));
    }
}
