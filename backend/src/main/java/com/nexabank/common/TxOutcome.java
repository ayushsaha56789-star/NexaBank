package com.nexabank.common;

/**
 * The result of a transaction that must commit even when the request fails: a failed sign-in
 * still has to save the incremented failure counter. The transaction returns the error instead
 * of throwing it (which would roll the counter back), and the caller throws after the commit.
 */
public record TxOutcome<T>(T value, ApiException error) {

    public static <T> TxOutcome<T> ok(T value) {
        return new TxOutcome<>(value, null);
    }

    public static <T> TxOutcome<T> fail(ApiException error) {
        return new TxOutcome<>(null, error);
    }

    /** The value, or throws the error. Call after the transaction committed. */
    public T get() {
        if (error != null) {
            throw error;
        }
        return value;
    }
}
