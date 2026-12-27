package com.nexabank.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nexabank.common.ApiException;
import com.nexabank.common.ClientInfo;

/** Public sign-in, registration and session endpoints, under /api/v1/auth. See backend/API.md. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService auth;
    private final SessionService sessions;
    private final RefreshCookies cookies;
    private final AuthRequestGuard guard;

    public AuthController(AuthService auth, SessionService sessions, RefreshCookies cookies, AuthRequestGuard guard) {
        this.auth = auth;
        this.sessions = sessions;
        this.cookies = cookies;
        this.guard = guard;
    }

    @PostMapping("/login")
    public AuthViews.ChallengeView login(@RequestBody AuthViews.LoginRequest body, HttpServletRequest request) {
        guard.checkOrigin(request);
        return auth.login(body.email(), body.password(), ClientInfo.of(request));
    }

    @PostMapping("/otp/verify")
    public AuthViews.AuthResponse verifyOtp(@RequestBody AuthViews.OtpVerifyRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        guard.checkOrigin(request);
        return open(auth.verifyLoginOtp(body.challengeId(), body.otp(), ClientInfo.of(request)), response);
    }

    @PostMapping("/otp/resend")
    public AuthViews.ChallengeView resend(@RequestBody AuthViews.ResendRequest body, HttpServletRequest request) {
        guard.checkOrigin(request);
        return auth.resend(body.challengeId());
    }

    @PostMapping("/register/otp")
    public AuthViews.ChallengeView registerOtp(@RequestBody AuthViews.RegisterOtpRequest body,
            HttpServletRequest request) {
        guard.checkOrigin(request);
        return auth.registerStart(body.firstName(), body.lastName(), body.email(), body.phone(), ClientInfo.of(request));
    }

    @PostMapping("/register/verify")
    public ResponseEntity<Void> registerVerify(@RequestBody AuthViews.OtpVerifyRequest body,
            HttpServletRequest request) {
        guard.checkOrigin(request);
        auth.registerVerify(body.challengeId(), body.otp());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/register")
    public AuthViews.AuthResponse register(@RequestBody AuthViews.RegisterRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        guard.checkOrigin(request);
        return open(auth.registerComplete(body.challengeId(), body.password(), ClientInfo.of(request)), response);
    }

    @PostMapping("/refresh")
    public AuthViews.AuthResponse refresh(HttpServletRequest request, HttpServletResponse response) {
        guard.checkCookieRequest(request);
        try {
            AuthViews.SignIn s = sessions.refresh(cookies.read(request), ClientInfo.of(request));
            if (s.refreshToken() != null) {
                cookies.write(response, s.refreshToken(), s.sessionExpiresAt());
            }
            return s.body();
        } catch (ApiException e) {
            cookies.clear(response);
            throw e;
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        guard.checkCookieRequest(request);
        sessions.logout(cookies.read(request));
        cookies.clear(response);
        return ResponseEntity.noContent().build();
    }

    private AuthViews.AuthResponse open(AuthViews.SignIn s, HttpServletResponse response) {
        cookies.write(response, s.refreshToken(), s.sessionExpiresAt());
        return s.body();
    }
}
