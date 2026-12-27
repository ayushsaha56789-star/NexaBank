package com.nexabank.bills;

import com.nexabank.seed.DemoSeedContributor;
import com.nexabank.seed.SeedBiller;
import com.nexabank.seed.SeedContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Saves the demo customer's billers with the bills the dataset gives them. They are dated
 * {@link #SEEDED_BILLER_AGE_DAYS} back, as the seeded payees are: billers saved in the last day
 * fall under the limit on paying new recipients, and the demo's billers aren't new.
 */
@Component
public class BillerSeedContributor implements DemoSeedContributor {

    /** The same age CustomerSetup gives the seeded payees. */
    static final long SEEDED_BILLER_AGE_DAYS = 180;

    private final BillerRepository billers;

    public BillerSeedContributor(BillerRepository billers) {
        this.billers = billers;
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public void seed(SeedContext ctx) {
        List<SeedBiller> seeds = ctx.dataset().billers();
        Instant added = ctx.clock().instant().minus(SEEDED_BILLER_AGE_DAYS, ChronoUnit.DAYS);
        for (int i = 0; i < seeds.size(); i++) {
            SeedBiller s = seeds.get(i);
            // Billers are listed newest first, so the dataset's first one is the latest saved.
            Instant saved = added.minusMillis(i + 1L);
            billers.save(new Biller(ctx.userId(), s.category(), s.provider(), s.consumerNumber(), s.nickname(),
                    s.amountDue(), s.dueDate(), s.status(), s.autopay(), saved));
        }
    }
}
