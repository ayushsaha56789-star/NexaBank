package com.nexabank.common;

import java.util.Objects;

/**
 * An in-app notification for a customer, published as a Spring application event by whatever
 * just happened (money moved, a card was blocked, a new device signed in).
 *
 * <p>The notifications module listens with a plain synchronous {@code @EventListener}, so the
 * notification row is written in the publisher's transaction: it commits or rolls back with the
 * action it describes. Publish from inside the transaction, after the change is made.
 *
 * <p>Text must be safe to show and must not hold secrets; use masked values (account
 * "XX1234", {@link Money#format}) only.
 *
 * @param kind  credit, debit, security, offer, reminder or info
 * @param link  an in-app route such as "/cards", or null
 */
public record CustomerAlert(String userId, String kind, String title, String body, String link) {

    public CustomerAlert {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(body, "body");
    }
}
