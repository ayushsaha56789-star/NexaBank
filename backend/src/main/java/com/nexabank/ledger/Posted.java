package com.nexabank.ledger;

/** A posting as written: the journal row, and the account with its new balance. */
public record Posted(LedgerEntry entry, Account account) {

    public MoneyMovement view() {
        return MoneyMovement.of(this);
    }
}
