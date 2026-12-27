package com.nexabank.seed;

/**
 * Writes one module's part of the demo data (cards, billers, goals, notifications, ...).
 *
 * <p>Every contributor bean is called by the demo seeder, in {@link #order()}, inside the same
 * transaction that created the customer, after the core rows (profile, accounts, transactions,
 * payees, UPI contacts, budgets) exist. Contributors must only insert rows for
 * {@link SeedContext#userId()}, must not move money (balances in the dataset are final), and
 * must not publish customer alerts: the dataset's own notifications are seeded as they are.
 *
 * <p>Demo data is only written when {@code nexa.demo.enabled} is on; outside demo mode a new
 * customer gets a profile and an empty savings account, and contributors are not called.
 */
public interface DemoSeedContributor {

    /** Lower runs first. Suggested: cards 100, billers 200, goals 300, notifications 900. */
    int order();

    void seed(SeedContext ctx);
}
