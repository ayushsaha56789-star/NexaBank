package com.nexabank.ledger;

import java.util.Set;

/** The app's journal vocabulary: categories and payment modes, as the frontend has them. */
public final class Ledger {

    public static final String CREDIT = "credit";
    public static final String DEBIT = "debit";

    public static final String SUCCESS = "success";
    public static final String PENDING = "pending";
    public static final String FAILED = "failed";

    public static final Set<String> CATEGORIES = Set.of("food", "groceries", "shopping", "travel", "bills",
            "entertainment", "rent", "investments", "health", "fuel", "transfers", "income");

    public static final Set<String> MODES = Set.of("UPI", "IMPS", "NEFT", "RTGS", "Card", "Auto-debit", "ATM");

    public static final Set<String> STATUSES = Set.of(SUCCESS, PENDING, FAILED);

    /** Column sizes of the transactions table. */
    static final int TITLE_MAX = 120;
    static final int SUBTITLE_MAX = 160;
    static final int NOTE_MAX = 140;
    static final int REFERENCE_MAX = 32;

    private Ledger() {
    }
}
