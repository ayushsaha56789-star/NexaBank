package com.nexabank.payees;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.nexabank.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payees")
public class PayeeController {

    private final PayeeService payees;

    public PayeeController(PayeeService payees) {
        this.payees = payees;
    }

    @GetMapping
    public List<PayeeView> list(@AuthenticationPrincipal CurrentUser me) {
        return payees.list(me.userId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PayeeView add(@AuthenticationPrincipal CurrentUser me, @RequestBody PayeeService.NewPayee body) {
        return payees.add(me.userId(), body);
    }

    @PutMapping("/{id}")
    public PayeeView edit(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestBody PayeeService.PayeeEdit body) {
        return payees.edit(me.userId(), id, body);
    }
}
