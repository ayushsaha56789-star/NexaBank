package com.nexabank.goals;

import com.nexabank.common.IdempotencyService;
import com.nexabank.goals.GoalMoneyService.CloseRequest;
import com.nexabank.goals.GoalMoneyService.FundRequest;
import com.nexabank.goals.GoalService.GoalBody;
import com.nexabank.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Savings goals. The list comes with the dashboard snapshot. Adding money to a goal and deleting
 * one (which moves its money back to an account) need an {@code Idempotency-Key}; neither needs
 * a step-up, as the money stays with the customer.
 */
@RestController
@RequestMapping("/api/v1/goals")
public class GoalController {

    private final GoalService service;
    private final GoalMoneyService money;
    private final IdempotencyService idempotency;

    public GoalController(GoalService service, GoalMoneyService money, IdempotencyService idempotency) {
        this.service = service;
        this.money = money;
        this.idempotency = idempotency;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SavingsGoalView create(@AuthenticationPrincipal CurrentUser me, @RequestBody(required = false) GoalBody body) {
        return service.create(me.userId(), body);
    }

    @PutMapping("/{id}")
    public SavingsGoalView update(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestBody(required = false) GoalBody body) {
        return service.update(me.userId(), id, body);
    }

    @PostMapping("/{id}/fund")
    public ResponseEntity<String> fund(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key,
            @RequestBody(required = false) FundRequest body) {
        FundRequest req = money.validate(body);
        return idempotency.execute(me, key, "goal-fund:" + id, req, HttpStatus.OK, () -> money.fund(me.userId(), id, req));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<String> delete(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String key,
            @RequestParam(name = "refundTo", required = false) String refundTo) {
        CloseRequest req = GoalMoneyService.closeRequest(refundTo);
        return idempotency.execute(me, key, "goal-delete:" + id, req, HttpStatus.OK, () -> money.close(me.userId(), id, req));
    }
}
