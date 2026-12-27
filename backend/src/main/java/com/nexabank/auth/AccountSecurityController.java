package com.nexabank.auth;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nexabank.common.ApiException;
import com.nexabank.security.CurrentUser;

/** The signed-in user's own credentials and devices, under /api/v1/me. */
@RestController
@RequestMapping("/api/v1/me")
public class AccountSecurityController {

    private final UserRepository users;
    private final MpinService mpin;
    private final PasswordService passwords;
    private final SessionService sessions;

    public AccountSecurityController(UserRepository users, MpinService mpin, PasswordService passwords,
            SessionService sessions) {
        this.users = users;
        this.mpin = mpin;
        this.passwords = passwords;
        this.sessions = sessions;
    }

    @GetMapping
    public AuthViews.MeView me(@AuthenticationPrincipal CurrentUser me) {
        User u = users.findById(me.userId()).orElseThrow(() -> ApiException.notFound("User"));
        return new AuthViews.MeView(u.getId(), u.fullName(), u.getEmail(),
                u.getRoles().stream().map(Enum::name).sorted().toList(), u.hasMpin());
    }

    @PostMapping("/mpin/verify")
    public AuthViews.StepUpView verifyMpin(@AuthenticationPrincipal CurrentUser me,
            @RequestBody AuthViews.MpinVerifyRequest body) {
        return mpin.verify(me, body.mpin(), body.purpose());
    }

    @PutMapping("/mpin")
    public ResponseEntity<Void> changeMpin(@AuthenticationPrincipal CurrentUser me,
            @RequestBody AuthViews.MpinChangeRequest body) {
        mpin.change(me, body.currentMpin(), body.newMpin());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/mpin")
    public ResponseEntity<Void> setMpin(@AuthenticationPrincipal CurrentUser me,
            @RequestBody AuthViews.MpinSetRequest body) {
        mpin.set(me, body.password(), body.newMpin());
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/password")
    public ResponseEntity<Void> changePassword(@AuthenticationPrincipal CurrentUser me,
            @RequestBody AuthViews.PasswordChangeRequest body) {
        passwords.change(me, body.currentPassword(), body.newPassword());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sessions")
    public List<AuthViews.SessionView> sessions(@AuthenticationPrincipal CurrentUser me) {
        return sessions.list(me);
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal CurrentUser me, @PathVariable("id") String id) {
        sessions.revoke(me, id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/sessions/revoke-others")
    public ResponseEntity<Void> revokeOthers(@AuthenticationPrincipal CurrentUser me) {
        sessions.revokeOthers(me);
        return ResponseEntity.noContent().build();
    }
}
