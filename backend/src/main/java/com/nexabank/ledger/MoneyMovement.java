package com.nexabank.ledger;

/** The response to a call that moved money: the journal row and the account after it. */
public record MoneyMovement(TransactionView transaction, AccountView account) {

    public static MoneyMovement of(Posted p) {
        return new MoneyMovement(TransactionView.of(p.entry()), AccountView.of(p.account()));
    }
}
