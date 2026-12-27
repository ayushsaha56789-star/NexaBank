package com.nexabank.payees;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

import com.nexabank.common.Masking;

/**
 * A payee as the app sees it. The account number is masked to its last four digits
 * ("XXXXXXXXXX7734"), which is all the app shows: a leaked token or an injected script can't
 * harvest full beneficiary account numbers from the payee list.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PayeeView(String id, String name, String nickname, String bank, String accountNumber, String ifsc,
        String upiId, boolean favourite, Instant lastPaid) {

    public static PayeeView of(Payee p) {
        return new PayeeView(p.getId(), p.getName(), p.getNickname(), p.getBank(),
                Masking.accountNumber(p.getAccountNumber()), p.getIfsc(), p.getUpiId(), p.isFavourite(),
                p.getLastPaid());
    }
}
