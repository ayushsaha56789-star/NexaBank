package com.nexabank.cards;

import com.nexabank.auth.StepUpPurpose;
import com.nexabank.auth.StepUpService;
import com.nexabank.cards.CardService.BlockRequest;
import com.nexabank.cards.CardService.CardUpdate;
import com.nexabank.common.IdempotencyService;
import com.nexabank.security.CurrentUser;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Cards page. The cards themselves come with the dashboard snapshot; these are the changes.
 * Paying the card bill (PAYMENT step-up) and redeeming points need an {@code Idempotency-Key}; the
 * step-up token is spent inside the idempotent action, so a replayed retry does not need a new one.
 */
@RestController
@RequestMapping("/api/v1/cards")
public class CardController {

    private final CardService service;
    private final CardPaymentService payments;
    private final IdempotencyService idempotency;
    private final StepUpService stepUp;

    public CardController(CardService service, CardPaymentService payments, IdempotencyService idempotency,
            StepUpService stepUp) {
        this.service = service;
        this.payments = payments;
        this.idempotency = idempotency;
        this.stepUp = stepUp;
    }

    /** Unfreezing, a switch on or a higher daily limit needs a CARD_CONTROLS step-up; making the card safer doesn't. */
    @PatchMapping("/{id}")
    public CardView update(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestBody CardUpdate body,
            @RequestHeader(name = StepUpService.HEADER, required = false) String stepUpToken) {
        return service.update(me.userId(), id, body,
                () -> stepUp.consume(me, StepUpPurpose.CARD_CONTROLS, stepUpToken));
    }

    /** The full number and CVV: never cached anywhere on the way. */
    @PostMapping("/{id}/reveal")
    public ResponseEntity<CardSecretsView> reveal(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestHeader(name = StepUpService.HEADER, required = false) String stepUpToken) {
        stepUp.consume(me, StepUpPurpose.CARD_REVEAL, stepUpToken);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
                .body(service.reveal(me.userId(), id));
    }

    @PostMapping("/{id}/block")
    public CardView block(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestBody(required = false) BlockRequest body,
            @RequestHeader(name = StepUpService.HEADER, required = false) String stepUpToken) {
        String reason = body == null ? null : body.reason();
        CardService.requireBlockReason(reason);
        stepUp.consume(me, StepUpPurpose.CARD_BLOCK, stepUpToken);
        return service.block(me.userId(), id, reason);
    }

    @PostMapping("/{id}/replace")
    public CardView replace(@AuthenticationPrincipal CurrentUser me, @PathVariable String id) {
        return service.replace(me.userId(), id);
    }

    @PostMapping("/{id}/pay")
    public ResponseEntity<String> pay(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key,
            @RequestHeader(name = StepUpService.HEADER, required = false) String stepUpToken,
            @RequestBody(required = false) CardPaymentService.PayRequest body) {
        CardPaymentService.PayRequest req = payments.validate(body);
        return idempotency.execute(me, key, "card-pay:" + id, req, HttpStatus.OK, () -> {
            stepUp.consume(me, StepUpPurpose.PAYMENT, stepUpToken);
            return payments.pay(me.userId(), id, req);
        });
    }

    /** The app posts an empty body; there is nothing to fingerprint but the card. */
    @PostMapping("/{id}/redeem")
    public ResponseEntity<String> redeem(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key) {
        return idempotency.execute(me, key, "card-redeem:" + id, Map.of(), HttpStatus.OK,
                () -> payments.redeem(me.userId(), id));
    }
}
