package com.nexabank.transfers;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nexabank.auth.StepUpPurpose;
import com.nexabank.auth.StepUpService;
import com.nexabank.common.IdempotencyService;
import com.nexabank.ledger.AccountView;
import com.nexabank.ledger.LedgerService;
import com.nexabank.security.CurrentUser;

/**
 * Transfers and top-ups. Both need an {@code Idempotency-Key}; a transfer also needs a
 * {@code X-Step-Up-Token} from an MPIN check (purpose PAYMENT), which is spent inside the
 * idempotent action, so a replayed retry does not need a new one.
 */
@RestController
@RequestMapping("/api/v1")
public class MoneyController {

    private final TransferService transfers;
    private final AddMoneyService addMoney;
    private final LedgerService ledger;
    private final IdempotencyService idempotency;
    private final StepUpService stepUp;

    public MoneyController(TransferService transfers, AddMoneyService addMoney, LedgerService ledger,
            IdempotencyService idempotency, StepUpService stepUp) {
        this.transfers = transfers;
        this.addMoney = addMoney;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.stepUp = stepUp;
    }

    @GetMapping("/accounts")
    public List<AccountView> accounts(@AuthenticationPrincipal CurrentUser me) {
        return ledger.accounts(me.userId());
    }

    @PostMapping("/transfers")
    public ResponseEntity<String> transfer(@AuthenticationPrincipal CurrentUser me,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key,
            @RequestHeader(name = StepUpService.HEADER, required = false) String stepUpToken,
            @RequestBody TransferService.TransferRequest body) {
        TransferService.TransferRequest req = transfers.validate(body);
        return idempotency.execute(me, key, "transfer", req, HttpStatus.OK, () -> {
            stepUp.consume(me, StepUpPurpose.PAYMENT, stepUpToken);
            return transfers.transfer(me.userId(), req);
        });
    }

    @PostMapping("/accounts/{id}/add-money")
    public ResponseEntity<String> addMoney(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key,
            @RequestBody AddMoneyService.AddMoneyRequest body) {
        AddMoneyService.AddMoneyRequest req = addMoney.validate(body);
        return idempotency.execute(me, key, "add-money:" + id, req, HttpStatus.OK,
                () -> addMoney.addMoney(me.userId(), id, req));
    }
}
