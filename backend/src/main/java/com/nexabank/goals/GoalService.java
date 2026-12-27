package com.nexabank.goals;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creating and editing savings goals. What a goal holds ({@code saved}) only changes when money is
 * moved in or refunded, which goes through the ledger and is added with it; anything the app sends
 * as {@code saved} here is ignored.
 */
@Service
public class GoalService {

    /** Far more than the page is built for; it keeps one account from filling the table. */
    static final int MAX_GOALS = 30;

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private final SavingsGoalRepository goals;
    private final AuditService audit;
    private final Clock clock;

    public GoalService(SavingsGoalRepository goals, AuditService audit, Clock clock) {
        this.goals = goals;
        this.audit = audit;
        this.clock = clock;
    }

    /** In the order they were made, as the app keeps them. */
    @Transactional(readOnly = true)
    public List<SavingsGoalView> list(String userId) {
        return goals.findByUserIdOrderByCreatedAtAscIdAsc(userId).stream().map(SavingsGoalView::of).toList();
    }

    /** {@code POST /goals}. */
    @Transactional
    public SavingsGoalView create(String userId, GoalBody body) {
        Instant now = clock.instant();
        GoalBody b = body == null ? GoalBody.EMPTY : body;
        check(b, BigDecimal.ZERO, true, now);
        if (goals.countByUserId(userId) >= MAX_GOALS) {
            throw ApiException.rule("TOO_MANY_GOALS", "You can have up to " + MAX_GOALS + " goals.");
        }
        BigDecimal monthly = GoalRules.monthlyToStore(b.monthly(), b.target(), BigDecimal.ZERO, b.targetDate(), now);
        SavingsGoal goal = new SavingsGoal(userId, b.name().strip(), b.icon(), b.target(), b.targetDate(), b.theme(),
                monthly, LocalDate.ofInstant(now, ZONE), now);
        goals.save(goal);
        audit.record(AuditActions.GOAL_ADD, AuditService.SUCCESS, userId, "goal " + goal.getId() + " target " + goal.getTarget().toPlainString());
        return SavingsGoalView.of(goal);
    }

    /** {@code PUT /goals/{id}}: the whole goal except what it holds. */
    @Transactional
    public SavingsGoalView update(String userId, String goalId, GoalBody body) {
        if (goalId == null || goalId.isBlank()) {
            throw ApiException.notFound("Goal");
        }
        SavingsGoal goal = goals.lockByIdAndUserId(goalId, userId).orElseThrow(() -> ApiException.notFound("Goal"));
        Instant now = clock.instant();
        GoalBody b = body == null ? GoalBody.EMPTY : body;
        // A goal made long ago may be close to its date; keeping that date is fine, moving it closer is not.
        boolean dateChanged = b.targetDate() == null || !b.targetDate().equals(goal.getTargetDate());
        check(b, goal.getSaved(), dateChanged, now);
        BigDecimal monthly = GoalRules.monthlyToStore(b.monthly(), b.target(), goal.getSaved(), b.targetDate(), now);
        goal.edit(b.name().strip(), b.icon(), b.target(), b.targetDate(), b.theme(), monthly, now);
        audit.record(AuditActions.GOAL_UPDATE, AuditService.SUCCESS, userId, "goal " + goal.getId() + " target " + goal.getTarget().toPlainString());
        return SavingsGoalView.of(goal);
    }

    private static void check(GoalBody b, BigDecimal saved, boolean checkDate, Instant now) {
        fail("name", GoalRules.nameProblem(b.name()));
        if (b.icon() == null || !GoalRules.ICONS.contains(b.icon())) {
            throw ApiException.invalidField("icon", "Choose an icon for the goal.");
        }
        if (b.theme() == null || !GoalRules.THEMES.contains(b.theme())) {
            throw ApiException.invalidField("theme", "Choose a colour for the goal.");
        }
        fail("target", GoalRules.targetProblem(b.target(), saved));
        if (checkDate) {
            fail("targetDate", GoalRules.targetDateProblem(b.targetDate(), now));
        }
        fail("monthly", GoalRules.monthlyProblem(b.monthly()));
    }

    private static void fail(String field, Optional<String> problem) {
        problem.ifPresent(m -> {
            throw ApiException.invalidField(field, m);
        });
    }

    /** The body of {@code POST /goals} and {@code PUT /goals/{id}}. A {@code saved} the app sends is ignored. */
    public record GoalBody(String name, String icon, BigDecimal target, LocalDate targetDate, String theme,
            BigDecimal monthly) {
        static final GoalBody EMPTY = new GoalBody(null, null, null, null, null, null);
    }
}
