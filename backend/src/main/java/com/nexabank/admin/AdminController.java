package com.nexabank.admin;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nexabank.admin.AdminViews.AuditPage;
import com.nexabank.admin.AdminViews.RevokeResult;
import com.nexabank.admin.AdminViews.StatusChange;
import com.nexabank.admin.AdminViews.UserDetail;
import com.nexabank.admin.AdminViews.UserSummary;
import com.nexabank.security.CurrentUser;

/**
 * Staff tools. The security chain lets only SUPPORT and ADMIN in; {@link AdminService} decides
 * which of the two each call needs and audits every call. Nothing here is cached by a browser.
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @GetMapping("/users")
    public ResponseEntity<List<UserSummary>> search(@AuthenticationPrincipal CurrentUser me,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return noStore(admin.search(me, q, limit));
    }

    @GetMapping("/users/{id}")
    public ResponseEntity<UserDetail> user(@AuthenticationPrincipal CurrentUser me, @PathVariable("id") String id) {
        return noStore(admin.user(me, id));
    }

    @PostMapping("/users/{id}/lock")
    public ResponseEntity<UserDetail> lock(@AuthenticationPrincipal CurrentUser me, @PathVariable("id") String id,
            @RequestBody(required = false) StatusChange body) {
        return noStore(admin.lock(me, id, body));
    }

    @PostMapping("/users/{id}/unlock")
    public ResponseEntity<UserDetail> unlock(@AuthenticationPrincipal CurrentUser me, @PathVariable("id") String id,
            @RequestBody(required = false) StatusChange body) {
        return noStore(admin.unlock(me, id, body));
    }

    @PostMapping("/users/{id}/sessions/revoke")
    public ResponseEntity<RevokeResult> revokeSessions(@AuthenticationPrincipal CurrentUser me,
            @PathVariable("id") String id, @RequestBody(required = false) StatusChange body) {
        return noStore(admin.revokeSessions(me, id, body));
    }

    @GetMapping("/audit")
    public ResponseEntity<AuditPage> audit(@AuthenticationPrincipal CurrentUser me,
            @RequestParam(name = "userId", required = false) String userId,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "before", required = false) Long before,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return noStore(admin.auditLog(me, blankToNull(userId), blankToNull(action), before, limit));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
