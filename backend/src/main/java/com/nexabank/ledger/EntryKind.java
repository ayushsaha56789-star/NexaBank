package com.nexabank.ledger;

/** Why a journal row was written. Stored by name (transactions.kind). */
public enum EntryKind {
    /** Imported demo history: no balance_after, and it moved no money in this system. */
    SEED,
    TRANSFER,
    ADD_MONEY,
    BILL_PAYMENT,
    CARD_PAYMENT,
    GOAL_FUNDING,
    GOAL_REFUND,
    /** The credit that opens a new fixed deposit account. */
    DEPOSIT_OPENING,
    /** The debit from the paying account when a fixed deposit is opened. */
    DEPOSIT_FUNDING
}
