package com.nexabank.deposits;

import com.nexabank.common.IdempotencyService;
import com.nexabank.deposits.DepositService.DepositRequest;
import com.nexabank.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fixed deposits. Opening one needs an {@code Idempotency-Key} but no step-up: the money stays in
 * the customer's own accounts. The deposits themselves are accounts and come with the snapshot.
 */
@RestController
@RequestMapping("/api/v1/deposits")
public class DepositController {

    private final DepositService deposits;
    private final IdempotencyService idempotency;

    public DepositController(DepositService deposits, IdempotencyService idempotency) {
        this.deposits = deposits;
        this.idempotency = idempotency;
    }

    @PostMapping
    public ResponseEntity<String> open(@AuthenticationPrincipal CurrentUser me,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key,
            @RequestBody(required = false) DepositRequest body) {
        DepositRequest req = deposits.validate(body);
        return idempotency.execute(me, key, "deposit-open", req, HttpStatus.CREATED, () -> deposits.open(me.userId(), req));
    }
}
