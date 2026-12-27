package com.nexabank.goals;

import com.nexabank.seed.DemoSeedContributor;
import com.nexabank.seed.SeedContext;
import com.nexabank.seed.SeedGoal;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/** Creates the demo customer's savings goals with what is already saved in each. */
@Component
public class GoalSeedContributor implements DemoSeedContributor {

    private final SavingsGoalRepository goals;

    public GoalSeedContributor(SavingsGoalRepository goals) {
        this.goals = goals;
    }

    @Override
    public int order() {
        return 300;
    }

    @Override
    public void seed(SeedContext ctx) {
        List<SeedGoal> seeds = ctx.dataset().goals();
        Instant now = ctx.clock().instant();
        for (int i = 0; i < seeds.size(); i++) {
            SeedGoal s = seeds.get(i);
            // One millisecond apart, so listing oldest first keeps the dataset's order.
            SavingsGoal goal = new SavingsGoal(ctx.userId(), s.name(), s.icon(), s.target(), s.targetDate(), s.theme(),
                    s.monthly(), s.createdOn(), now.minusMillis(seeds.size() - i));
            goal.seedSaved(s.saved());
            goals.save(goal);
        }
    }
}
