package com.nexabank.notifications;

import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** What a notification may say and link to. Pure rules, no Spring. */
public final class NotificationRules {

    /** Every kind the notifications table accepts. */
    public static final Set<String> KINDS = Set.of("credit", "debit", "security", "offer", "reminder", "info");

    /**
     * The kinds the app may post itself. Money (credit, debit) and security alerts are written by
     * the server when the thing happens, so a client can never fake "₹50,000 credited" or "New sign-in".
     */
    public static final Set<String> CLIENT_KINDS = Set.of("info", "reminder", "offer");

    public static final int MAX_TITLE = 100;
    public static final int MAX_BODY = 300;
    public static final int MAX_LINK = 100;

    /** How many notifications the app is sent, newest first, as the app keeps at most 40. */
    public static final int LIST_SIZE = 40;

    /** How many are kept per customer; older ones are deleted when a new one arrives. */
    public static final int KEEP = 200;

    /** The most ids one "mark as read" may name. */
    public static final int MAX_READ_IDS = 200;

    /** An in-app route such as "/app/bills" or "/app/savings?goal=gol_...": never another site. */
    private static final Pattern LINK = Pattern.compile("/app(?:[/?#][A-Za-z0-9\\-._~/?#=&%+]*)?");

    private static final String ELLIPSIS = "…";

    private NotificationRules() {
    }

    public static boolean isValidLink(String link) {
        return link != null && link.length() <= MAX_LINK && LINK.matcher(link).matches();
    }

    public static Optional<String> clientKindProblem(String kind) {
        if (kind == null || !KINDS.contains(kind)) {
            return Optional.of("Choose a notification kind.");
        }
        return CLIENT_KINDS.contains(kind) ? Optional.empty()
                : Optional.of("Only the bank can send this kind of notification.");
    }

    /**
     * Shortens text to at most {@code max} characters as MySQL counts them (code points), ending
     * it with "…" when something was cut. Never splits an emoji or other surrogate pair.
     */
    public static String fit(String text, int max) {
        if (max < 1) {
            throw new IllegalArgumentException("max must be at least 1");
        }
        String s = text == null ? "" : text.strip();
        if (s.codePointCount(0, s.length()) <= max) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, max - 1)).stripTrailing() + ELLIPSIS;
    }
}
