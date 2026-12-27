package com.nexabank.bills;

import com.nexabank.bills.BillerService.BillerEdit;
import com.nexabank.bills.BillerService.NewBiller;
import com.nexabank.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Saved billers. The list comes with the dashboard snapshot; paying a bill is added with the ledger. */
@RestController
@RequestMapping("/api/v1/billers")
public class BillerController {

    private final BillerService service;

    public BillerController(BillerService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BillerView add(@AuthenticationPrincipal CurrentUser me, @RequestBody(required = false) NewBiller body) {
        return service.add(me.userId(), body);
    }

    @PutMapping("/{id}")
    public BillerView edit(@AuthenticationPrincipal CurrentUser me, @PathVariable String id,
            @RequestBody(required = false) BillerEdit body) {
        return service.edit(me.userId(), id, body);
    }
}
