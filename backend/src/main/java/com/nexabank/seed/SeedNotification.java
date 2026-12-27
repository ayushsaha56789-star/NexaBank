package com.nexabank.seed;

import java.time.Instant;

/** A notification. {@code kind} is "credit", "debit", "security", "offer", "reminder" or "info". */
public record SeedNotification(String kind, String title, String body, Instant time, boolean read, String link) {
}
