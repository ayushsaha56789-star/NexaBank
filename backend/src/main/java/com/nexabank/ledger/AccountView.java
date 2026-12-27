package com.nexabank.ledger;

import java.math.BigDecimal;
import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonInclude;

/** An account as the app's {@code Account} model has it. Null fields are left out. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AccountView(
        String id,
        String type,
        String name,
        String number,
        String ifsc,
        String branch,
        BigDecimal balance,
        BigDecimal interestRate,
        LocalDate openedOn,
        String nominee,
        LocalDate maturityDate,
        BigDecimal maturityAmount,
        Boolean primary) {

    public static AccountView of(Account a) {
        return new AccountView(a.getId(), a.getType(), a.getName(), a.getNumber(), a.getIfsc(), a.getBranch(),
                a.getBalance(), a.getInterestRate(), a.getOpenedOn(), a.getNominee(), a.getMaturityDate(),
                a.getMaturityAmount(), a.isPrimary() ? Boolean.TRUE : null);
    }
}
