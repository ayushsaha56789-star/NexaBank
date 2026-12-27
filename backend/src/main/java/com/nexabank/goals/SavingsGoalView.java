package com.nexabank.goals;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A goal as the app's {@code SavingsGoal} model has it. */
public record SavingsGoalView(
        String id,
        String name,
        String icon,
        BigDecimal target,
        BigDecimal saved,
        LocalDate targetDate,
        String theme,
        BigDecimal monthly,
        LocalDate createdOn) {

    public static SavingsGoalView of(SavingsGoal g) {
        return new SavingsGoalView(g.getId(), g.getName(), g.getIcon(), g.getTarget(), g.getSaved(), g.getTargetDate(),
                g.getTheme(), g.getMonthly(), g.getCreatedOn());
    }
}
