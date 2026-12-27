package com.nexabank.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed {@code nexa.*} settings. Defaults live in application.yml; secrets come from the
 * environment and are checked at startup by {@link StartupSecurityCheck}.
 */
@ConfigurationProperties("nexa")
public record NexaProperties(
        String appOrigins,
        boolean corsEnabled,
        int requestMaxBytes,
        Jwt jwt,
        Session session,
        Cookie cookie,
        Crypto crypto,
        PasswordHashing passwordHashing,
        Otp otp,
        Login login,
        Mpin mpin,
        StepUp stepUp,
        Limits limits,
        RateLimit rateLimit,
        Demo demo,
        AdminBootstrap adminBootstrap) {

    /** The configured browser origins, trimmed, without empty entries. */
    public List<String> allowedOrigins() {
        if (appOrigins == null || appOrigins.isBlank()) {
            return List.of();
        }
        return Arrays.stream(appOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public record Jwt(String issuer, String audience, String secret, Duration accessTtl, Duration clockSkew) {
    }

    public record Session(Duration idleTimeout, Duration absoluteTimeout, Duration refreshGrace, int maxPerUser) {
    }

    public record Cookie(String name, boolean secure, String path) {
    }

    public record Crypto(String fieldKeys, String activeFieldKey, String hmacKey, String cvvKey) {
    }

    public record PasswordHashing(int memoryKib, int iterations, int parallelism, int maxConcurrent) {
    }

    public record Otp(
            Duration ttl,
            int maxAttempts,
            Duration resendAfter,
            int maxSends,
            Duration registerWindow,
            String delivery,
            boolean logCodes,
            String mailFrom) {
    }

    public record Login(int maxFailures, Duration lockout) {
    }

    public record Mpin(int maxFailures, Duration lockout) {
    }

    public record StepUp(Duration ttl) {
    }

    public record Limits(
            BigDecimal impsMax,
            BigDecimal neftMax,
            BigDecimal rtgsMin,
            BigDecimal rtgsMax,
            BigDecimal upiMax,
            BigDecimal upiDaily,
            Duration newPayeeWindow,
            BigDecimal newPayeeTotal,
            int newPayeesPerWindow,
            BigDecimal dailyOutbound,
            Duration mpinResetWindow,
            BigDecimal mpinResetTotal,
            BigDecimal addMoneyMax,
            BigDecimal addMoneyDaily) {
    }

    public record RateLimit(int authPerIp, int loginPerEmail, int registerPerIp, int apiPerUser, int mpinPerUser,
            int anonymousPerIp) {
    }

    public record Demo(boolean enabled, boolean allowInProduction, String email, String password, String otp, String mpin) {
    }

    public record AdminBootstrap(String email, String password, String phone, String firstName, String lastName) {
    }
}
