package com.nexabank.auth;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** Request and response bodies of the auth and account-security endpoints. */
public final class AuthViews {

    private AuthViews() {
    }

    // ---- requests -------------------------------------------------------------------------------

    public record LoginRequest(String email, String password) {
        @Override
        public String toString() {
            return "LoginRequest[]";
        }
    }

    public record OtpVerifyRequest(String challengeId, String otp) {
        @Override
        public String toString() {
            return "OtpVerifyRequest[]";
        }
    }

    public record ResendRequest(String challengeId) {
    }

    public record RegisterOtpRequest(String firstName, String lastName, String email, String phone) {
    }

    public record RegisterRequest(String challengeId, String password) {
        @Override
        public String toString() {
            return "RegisterRequest[]";
        }
    }

    public record MpinVerifyRequest(String mpin, String purpose) {
        @Override
        public String toString() {
            return "MpinVerifyRequest[purpose=" + purpose + "]";
        }
    }

    public record MpinChangeRequest(String currentMpin, String newMpin) {
        @Override
        public String toString() {
            return "MpinChangeRequest[]";
        }
    }

    public record MpinSetRequest(String password, String newMpin) {
        @Override
        public String toString() {
            return "MpinSetRequest[]";
        }
    }

    public record PasswordChangeRequest(String currentPassword, String newPassword) {
        @Override
        public String toString() {
            return "PasswordChangeRequest[]";
        }
    }

    // ---- responses ------------------------------------------------------------------------------

    /**
     * A one-time code was sent. {@code devOtp} is present only in development and the sandbox,
     * and never for a staff (SUPPORT or ADMIN) sign-in.
     */
    public record ChallengeView(String challengeId, String destination, long expiresIn, long resendIn,
            String devOtp) {
    }

    public record UserView(String id, String name, String email, List<String> roles, Boolean isNew) {
    }

    public record AuthResponse(String accessToken, String tokenType, long expiresIn, UserView user) {
    }

    /**
     * A signed-in result: the body plus, for the controller only, the refresh token to set as a
     * cookie (null when the cookie stays as it is) and when the session ends.
     */
    public record SignIn(AuthResponse body, @JsonIgnore String refreshToken, @JsonIgnore Instant sessionExpiresAt) {
        @Override
        public String toString() {
            return "SignIn[]";
        }
    }

    public record MeView(String id, String name, String email, List<String> roles, boolean mpinSet) {
    }

    public record StepUpView(String stepUpToken, long expiresIn) {
        @Override
        public String toString() {
            return "StepUpView[]";
        }
    }

    public record SessionView(String id, String device, String ip, Instant createdAt, Instant lastSeenAt,
            boolean current) {
    }
}
