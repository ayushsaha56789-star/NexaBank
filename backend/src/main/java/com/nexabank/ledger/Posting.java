package com.nexabank.ledger;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * What to write to the journal for one credit or debit. Build with
 * {@code Posting.of(userId, accountId, amount, kind).title(..).category(..).mode(..).build()}.
 *
 * @param reference the bank reference shown to the customer; see {@link References}. Defaults
 *                  to a 12-digit reference for the mode.
 * @param relatedId the payee, card, biller, goal or deposit this posting is for, if any
 */
public record Posting(String userId, String accountId, BigDecimal amount, EntryKind kind, String title,
        String subtitle, String category, String mode, String reference, String note, String relatedId) {

    public Posting {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(kind, "kind");
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("A posting needs a title");
        }
        if (!Ledger.CATEGORIES.contains(category)) {
            throw new IllegalArgumentException("Unknown category: " + category);
        }
        if (!Ledger.MODES.contains(mode)) {
            throw new IllegalArgumentException("Unknown mode: " + mode);
        }
        subtitle = subtitle == null ? "" : subtitle;
        reference = reference == null ? References.forMode(mode) : reference;
        if (reference.length() > Ledger.REFERENCE_MAX) {
            throw new IllegalArgumentException("Reference too long");
        }
    }

    public static Builder of(String userId, String accountId, BigDecimal amount, EntryKind kind) {
        return new Builder(userId, accountId, amount, kind);
    }

    public static final class Builder {
        private final String userId;
        private final String accountId;
        private final BigDecimal amount;
        private final EntryKind kind;
        private String title;
        private String subtitle;
        private String category;
        private String mode;
        private String reference;
        private String note;
        private String relatedId;

        private Builder(String userId, String accountId, BigDecimal amount, EntryKind kind) {
            this.userId = userId;
            this.accountId = accountId;
            this.amount = amount;
            this.kind = kind;
        }

        public Builder title(String v) {
            this.title = v;
            return this;
        }

        public Builder subtitle(String v) {
            this.subtitle = v;
            return this;
        }

        public Builder category(String v) {
            this.category = v;
            return this;
        }

        public Builder mode(String v) {
            this.mode = v;
            return this;
        }

        public Builder reference(String v) {
            this.reference = v;
            return this;
        }

        public Builder note(String v) {
            this.note = v;
            return this;
        }

        public Builder relatedId(String v) {
            this.relatedId = v;
            return this;
        }

        public Posting build() {
            return new Posting(userId, accountId, amount, kind, title, subtitle, category, mode, reference, note,
                    relatedId);
        }
    }
}
