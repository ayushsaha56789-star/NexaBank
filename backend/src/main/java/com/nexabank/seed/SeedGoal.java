package com.nexabank.seed;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A savings goal. {@code icon} and {@code theme} use the frontend's names ("plane", "sunset"). */
public record SeedGoal(
        String name,
        String icon,
        BigDecimal target,
        BigDecimal saved,
        LocalDate targetDate,
        String theme,
        BigDecimal monthly,
        LocalDate createdOn) {
}
