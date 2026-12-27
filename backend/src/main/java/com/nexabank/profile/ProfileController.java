package com.nexabank.profile;

import java.math.BigDecimal;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nexabank.security.CurrentUser;

/** The signed-in customer's own profile and budgets: always {@code me}, never an id in the path. */
@RestController
@RequestMapping("/api/v1/me")
public class ProfileController {

    private final ProfileService profiles;

    public ProfileController(ProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping("/profile")
    public UserProfileView profile(@AuthenticationPrincipal CurrentUser me) {
        return profiles.view(me.userId());
    }

    @PutMapping("/profile")
    public UserProfileView changeAddress(@AuthenticationPrincipal CurrentUser me,
            @RequestBody ProfileService.AddressChange body) {
        return profiles.changeAddress(me.userId(), body);
    }

    @GetMapping("/budgets")
    public Map<String, BigDecimal> budgets(@AuthenticationPrincipal CurrentUser me) {
        return profiles.budgets(me.userId());
    }

    @PutMapping("/budgets")
    public ResponseEntity<Void> replaceBudgets(@AuthenticationPrincipal CurrentUser me,
            @RequestBody Map<String, BigDecimal> body) {
        profiles.replaceBudgets(me.userId(), body);
        return ResponseEntity.noContent().build();
    }
}
