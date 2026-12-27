package com.nexabank.auth;

import org.springframework.http.HttpStatus;

import com.nexabank.common.ApiException;

/** The sign-in, OTP and credential errors, with codes the app relies on (see backend/API.md). */
public final class AuthErrors {

    private AuthErrors() {
    }

    public static ApiException badCredentials() {
        return ApiException.badRequest("BAD_CREDENTIALS", "The email or password is incorrect.");
    }

    public static ApiException accountLocked(long seconds) {
        return ApiException.locked("ACCOUNT_LOCKED",
                "Too many failed attempts. Try again in " + minutes(seconds) + ".", seconds);
    }

    public static ApiException accountDisabled() {
        return ApiException.forbidden("ACCOUNT_DISABLED",
                "Your account is blocked. Please contact customer care.");
    }

    public static ApiException otpExpired() {
        return ApiException.badRequest("OTP_EXPIRED", "This code is no longer valid. Please start again.");
    }

    public static ApiException otpInvalid(int attemptsLeft) {
        String message = attemptsLeft > 0 ? "That code is incorrect." : "Too many wrong codes. Please start again.";
        return ApiException.rule("OTP_INVALID", message).with("attemptsLeft", attemptsLeft);
    }

    public static ApiException resendTooSoon(long seconds) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RESEND_TOO_SOON",
                "Please wait a moment before asking for a new code.").with("retryAfter", Math.max(1, seconds));
    }

    public static ApiException sendLimit() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "OTP_SEND_LIMIT",
                "Too many codes were sent. Please try again later.").with("retryAfter", 900);
    }

    public static ApiException emailTaken() {
        return ApiException.conflict("EMAIL_TAKEN", "This email already has an account. Sign in instead.");
    }

    public static ApiException registrationExpired() {
        return ApiException.badRequest("OTP_EXPIRED", "Your verification has expired. Please start again.");
    }

    public static ApiException sessionExpired() {
        return ApiException.unauthorized("SESSION_EXPIRED", "Your session has ended. Please sign in again.");
    }

    public static ApiException csrf() {
        return ApiException.forbidden("CSRF_CHECK_FAILED", "This request was refused.");
    }

    public static ApiException mpinInvalid(int attemptsLeft) {
        return ApiException.rule("MPIN_INVALID", attemptsLeft == 1
                ? "Incorrect MPIN. 1 attempt left." : "Incorrect MPIN. " + attemptsLeft + " attempts left.")
                .with("attemptsLeft", attemptsLeft);
    }

    public static ApiException mpinLocked(long seconds) {
        return ApiException.locked("MPIN_LOCKED",
                "Your MPIN is locked after too many wrong attempts. Try again in " + minutes(seconds)
                        + " or reset it with your password.", seconds);
    }

    public static ApiException mpinNotSet() {
        return ApiException.rule("MPIN_NOT_SET", "Set your MPIN first.");
    }

    public static ApiException passwordInvalid() {
        return ApiException.rule("PASSWORD_INVALID", "Your password is incorrect.");
    }

    public static ApiException stepUpRequired() {
        return ApiException.forbidden("STEP_UP_REQUIRED", "Confirm with your MPIN to continue.");
    }

    static String minutes(long seconds) {
        long m = Math.max(1, (seconds + 59) / 60);
        if (m >= 60 && m % 60 == 0) {
            long h = m / 60;
            return h == 1 ? "1 hour" : h + " hours";
        }
        return m == 1 ? "1 minute" : m + " minutes";
    }
}
