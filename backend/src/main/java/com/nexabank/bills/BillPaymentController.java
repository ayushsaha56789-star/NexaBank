package com.nexabank.bills;

import com.nexabank.auth.StepUpPurpose;
import com.nexabank.auth.StepUpService;
import com.nexabank.bills.BillPaymentService.PayRequest;
import com.nexabank.common.IdempotencyService;
import com.nexabank.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Paying a bill. It needs an {@code Idempotency-Key} and a PAYMENT step-up token, which is spent
 * inside the idempotent action, so a replayed retry does not need a new one.
 */
@RestController
@RequestMapping("/api/v1/bills")
public class BillPaymentController {

    private final BillPaymentService payments;
    private final IdempotencyService idempotency;
    private final StepUpService stepUp;

    public BillPaymentController(BillPaymentService payments, IdempotencyService idempotency, StepUpService stepUp) {
        this.payments = payments;
        this.idempotency = idempotency;
        this.stepUp = stepUp;
    }

    @PostMapping("/{id}/pay")
    public ResponseEntity<String> pay(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key,
            @RequestHeader(name = StepUpService.HEADER, required = false) String stepUpToken,
            @RequestBody(required = false) PayRequest body) {
        PayRequest req = payments.validate(body);
        return idempotency.execute(me, key, "bill-pay:" + id, req, HttpStatus.OK, () -> {
            stepUp.consume(me, StepUpPurpose.PAYMENT, stepUpToken);
            return payments.pay(me.userId(), id, req);
        });
    }
}
