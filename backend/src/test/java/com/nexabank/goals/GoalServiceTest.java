package com.nexabank.goals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.goals.GoalService.GoalBody;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GoalServiceTest {

    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    /** 27 Dec 2026, 22:00 UTC: already the 28th in India. */
    private static final Instant NOW = Instant.parse("2026-12-27T22:00:00Z");

    private final SavingsGoalRepository repo = mock(SavingsGoalRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final GoalService service = new GoalService(repo, audit, Clock.fixed(NOW, ZoneOffset.UTC));

    private static GoalBody body(String name, String target, String date, String monthly) {
        return new GoalBody(name, "plane", target == null ? null : new BigDecimal(target),
                date == null ? null : LocalDate.parse(date), "sunset", monthly == null ? null : new BigDecimal(monthly));
    }

    @Test
    void theFormsRules() {
        assertEquals(Optional.of("Give your goal a name."), GoalRules.nameProblem("   "));
        assertEquals(Optional.of("Keep it under 32 characters."), GoalRules.nameProblem("x".repeat(33)));
        assertEquals(Optional.empty(), GoalRules.nameProblem(" " + "x".repeat(32) + " "));

        BigDecimal none = BigDecimal.ZERO;
        assertEquals(Optional.of("Enter a target amount."), GoalRules.targetProblem(null, none));
        assertEquals(Optional.of("Target must be at least ₹1,000."), GoalRules.targetProblem(new BigDecimal("999"), none));
        assertEquals(Optional.of("Target can be up to ₹5 crore."), GoalRules.targetProblem(new BigDecimal("50000000.01"), none));
        assertEquals(Optional.empty(), GoalRules.targetProblem(new BigDecimal("50000000"), none));
        assertEquals(Optional.of("You have already saved ₹1,20,000."),
                GoalRules.targetProblem(new BigDecimal("100000"), new BigDecimal("120000")));

        // 30 days from 27 Dec 2026 22:00 UTC is 26 Jan 2027 (UTC), as the form computes it.
        assertEquals(LocalDate.parse("2027-01-26"), GoalRules.minTargetDate(NOW));
        assertEquals(Optional.of("Pick a date at least a month away."),
                GoalRules.targetDateProblem(LocalDate.parse("2027-01-25"), NOW));
        assertEquals(Optional.empty(), GoalRules.targetDateProblem(LocalDate.parse("2027-01-26"), NOW));
        assertEquals(Optional.of("Monthly saving can't be negative."), GoalRules.monthlyProblem(new BigDecimal("-1")));
    }

    /** draftSuggestion in savings.ts, run in Node with the same clock. */
    @Test
    void theSuggestedMonthlySavingIsTheApps() {
        // 1,00,000 by 2027-12-28 (midnight UTC, 365 days 2 hours away), 12 months of 30.44 days -> 8,333.33 -> 8,400.
        assertEquals(new BigDecimal("8400.00"),
                GoalRules.suggestedMonthly(new BigDecimal("100000"), BigDecimal.ZERO, LocalDate.parse("2027-12-28"), NOW));
        // Saved money counts.
        assertEquals(new BigDecimal("4200.00"),
                GoalRules.suggestedMonthly(new BigDecimal("100000"), new BigDecimal("50000"), LocalDate.parse("2027-12-28"), NOW));
        // A small target can round up past itself; what is stored is capped at the target.
        assertEquals(new BigDecimal("1100.00"),
                GoalRules.suggestedMonthly(new BigDecimal("1050"), BigDecimal.ZERO, LocalDate.parse("2027-01-26"), NOW));
        assertEquals(new BigDecimal("1050.00"),
                GoalRules.monthlyToStore(null, new BigDecimal("1050"), BigDecimal.ZERO, LocalDate.parse("2027-01-26"), NOW));
    }

    @Test
    void creatingAGoal() {
        SavingsGoalView v = service.create(USER, body("  Goa trip ", "60000", "2027-06-30", null));
        assertEquals("Goa trip", v.name());
        assertEquals(new BigDecimal("0.00"), v.saved());
        assertEquals(LocalDate.parse("2027-06-30"), v.targetDate());
        assertEquals(LocalDate.parse("2026-12-28"), v.createdOn(), "today in India");
        assertTrue(v.monthly().signum() > 0);
        assertTrue(v.id().startsWith("gol_"));
        verify(repo).save(any());
        verify(audit).record(AuditActions.GOAL_ADD, AuditService.SUCCESS, USER, "goal " + v.id() + " target 60000.00");
    }

    @Test
    void badGoalsAreRefusedField() {
        assertField("Give your goal a name.", null);
        assertField("Pick a target date.", body("Car", "500000", null, "0"));
        assertField("Pick a date at least a month away.", body("Car", "500000", "2027-01-10", "0"));
        assertField("Choose an icon for the goal.", new GoalBody("Car", "rocket", new BigDecimal("500000"),
                LocalDate.parse("2028-01-01"), "sunset", null));
        assertField("Choose a colour for the goal.", new GoalBody("Car", "car", new BigDecimal("500000"),
                LocalDate.parse("2028-01-01"), "red", null));
        when(repo.countByUserId(USER)).thenReturn((long) GoalService.MAX_GOALS);
        assertEquals(422, assertThrows(ApiException.class,
                () -> service.create(USER, body("Car", "500000", "2028-01-01", "0"))).status().value());
        verify(repo, never()).save(any());
    }

    @Test
    void editingAGoalKeepsWhatItHolds() {
        SavingsGoal goal = new SavingsGoal(USER, "Emergency fund", "shield-check", new BigDecimal("300000"),
                LocalDate.parse("2027-01-05"), "ocean", new BigDecimal("10000"), LocalDate.parse("2026-01-05"),
                NOW.minusSeconds(3600));
        goal.addToSaved(new BigDecimal("120000"), NOW.minusSeconds(60));
        when(repo.lockByIdAndUserId(goal.getId(), USER)).thenReturn(Optional.of(goal));

        // The date is less than a month away but unchanged, so the rest can still be edited.
        SavingsGoalView v = service.update(USER, goal.getId(), new GoalBody("Rainy day", "shield-check",
                new BigDecimal("350000"), LocalDate.parse("2027-01-05"), "ocean", new BigDecimal("12000")));
        assertEquals("Rainy day", v.name());
        assertEquals(new BigDecimal("120000.00"), v.saved());
        assertEquals(new BigDecimal("12000.00"), v.monthly());

        assertEquals("You have already saved ₹1,20,000.", assertThrows(ApiException.class, () -> service.update(USER,
                goal.getId(), new GoalBody("Rainy day", "shield-check", new BigDecimal("100000"),
                        LocalDate.parse("2027-01-05"), "ocean", null))).getMessage());
        assertEquals("Pick a date at least a month away.", assertThrows(ApiException.class, () -> service.update(USER,
                goal.getId(), new GoalBody("Rainy day", "shield-check", new BigDecimal("350000"),
                        LocalDate.parse("2027-01-04"), "ocean", null))).getMessage());

        when(repo.lockByIdAndUserId(goal.getId(), "usr_someoneelsexxxxxxxx")).thenReturn(Optional.empty());
        assertEquals(404, assertThrows(ApiException.class, () -> service.update("usr_someoneelsexxxxxxxx", goal.getId(),
                body("x", "5000", "2028-01-01", null))).status().value());
    }

    private void assertField(String message, GoalBody body) {
        ApiException e = assertThrows(ApiException.class, () -> service.create(USER, body));
        assertEquals(400, e.status().value());
        assertEquals(message, e.getMessage());
    }
}
