package com.nexabank.seed;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;

/**
 * What a {@link DemoSeedContributor} gets when demo data is written for a customer.
 *
 * <p>By the time contributors run, the core seeder has already written the customer's profile,
 * accounts, transactions, payees, UPI contacts and budgets, in the same transaction.
 *
 * @param userId     the customer the rows belong to
 * @param dataset    the demo dataset, already built for this customer's name
 * @param accountIds dataset account key ("acc-sav", "acc-sal", "acc-fd") to the real account id
 * @param clock      the application clock; use it for created_at / updated_at
 */
public record SeedContext(String userId, DemoDataset dataset, Map<String, String> accountIds, Clock clock) {

    public SeedContext {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(dataset, "dataset");
        Objects.requireNonNull(clock, "clock");
        accountIds = Map.copyOf(accountIds);
    }

    /** The real id of a dataset account key; fails loudly if the dataset references an unknown key. */
    public String accountId(String key) {
        String id = accountIds.get(key);
        if (id == null) {
            throw new IllegalStateException("Demo dataset references an unknown account key: " + key);
        }
        return id;
    }

    /** Like {@link #accountId} but null-safe, for optional links such as a card's linked account. */
    public String accountIdOrNull(String key) {
        return key == null ? null : accountId(key);
    }
}
