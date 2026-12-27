package com.nexabank.config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Refuses to start with an unsafe configuration.
 *
 * <p>Always: every secret is set, is base64 and has at least 32 bytes, and the JWT, HMAC, CVV
 * and field keys are all different.
 *
 * <p>Strict, that is under {@code prod} and under any profiles but {@code dev} and {@code test}
 * (so a deployment that forgets to name a profile is held to production rules, not let off):
 * no DEV-ONLY or TEST-ONLY key (those decode to text starting with that marker), Secure
 * cookies, at least one https app origin, OTP codes are not logged, OTPs are sent by email, and
 * demo mode is off unless {@code nexa.demo.allow-in-production} marks this as a public sandbox
 * (in which case customers' one-time codes are returned in the API response, so the sandbox must
 * never hold real customers; staff codes never are).
 */
@Component
public class StartupSecurityCheck implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(StartupSecurityCheck.class);

    private final NexaProperties props;
    private final Environment env;

    public StartupSecurityCheck(NexaProperties props, Environment env) {
        this.props = props;
        this.env = env;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> problems = new ArrayList<>();
        boolean prod = isStrict(env); // production rules

        List<byte[]> keys = new ArrayList<>();
        keys.add(key(problems, "NEXA_JWT_SECRET", props.jwt().secret(), prod));
        keys.add(key(problems, "NEXA_HMAC_KEY", props.crypto().hmacKey(), prod));
        keys.add(key(problems, "NEXA_CVV_KEY", props.crypto().cvvKey(), prod));
        String ring = props.crypto().fieldKeys();
        if (ring == null || ring.isBlank()) {
            problems.add("NEXA_FIELD_KEYS is not set");
        } else {
            for (String entry : ring.split(",")) {
                int colon = entry.indexOf(':');
                keys.add(key(problems, "NEXA_FIELD_KEYS[" + (colon > 0 ? entry.substring(0, colon).trim() : "?") + "]",
                        colon > 0 ? entry.substring(colon + 1) : "", prod));
            }
        }
        for (int i = 0; i < keys.size(); i++) {
            for (int j = i + 1; j < keys.size(); j++) {
                if (keys.get(i) != null && Arrays.equals(keys.get(i), keys.get(j))) {
                    problems.add("Two of the configured keys are identical; every key must be different");
                }
            }
        }

        if (props.otp().maxAttempts() < 1 || props.otp().maxAttempts() > 10) {
            problems.add("nexa.otp.max-attempts must be between 1 and 10");
        }
        if (props.login().maxFailures() < 1 || props.mpin().maxFailures() < 1) {
            problems.add("Lockout thresholds must be at least 1");
        }
        if (props.jwt().accessTtl().toMinutes() > 60) {
            problems.add("nexa.jwt.access-ttl must be at most 60 minutes");
        }

        if (prod) {
            if (!props.cookie().secure()) {
                problems.add("nexa.cookie.secure must be true in production");
            }
            List<String> origins = props.allowedOrigins();
            if (origins.isEmpty()) {
                problems.add("NEXA_APP_ORIGINS must list the app's https origin(s) in production");
            }
            for (String o : origins) {
                if (!o.toLowerCase(Locale.ROOT).startsWith("https://")) {
                    problems.add("NEXA_APP_ORIGINS must use https in production: " + o);
                }
            }
            if (props.otp().logCodes()) {
                problems.add("nexa.otp.log-codes must be false in production");
            }
            boolean sandbox = props.demo().enabled() && props.demo().allowInProduction();
            if (props.demo().enabled() && !props.demo().allowInProduction()) {
                problems.add("Demo mode is on in production; set nexa.demo.allow-in-production only for a public sandbox");
            }
            if ("log".equalsIgnoreCase(props.otp().delivery()) && !sandbox) {
                problems.add("NEXA_OTP_DELIVERY=log is not allowed in production");
            }
            if (sandbox) {
                log.warn("SANDBOX MODE: demo data and demo codes are enabled in production. Never use this "
                        + "deployment for real customers.");
            }
        }

        if (!problems.isEmpty()) {
            throw new IllegalStateException("Unsafe configuration, refusing to start"
                    + (prod && !env.acceptsProfiles(Profiles.of("prod"))
                            ? " (production rules apply: no dev or test profile is active)" : "")
                    + ":\n - " + String.join("\n - ", problems));
        }
    }

    /** Production rules apply unless this is only a dev or test run. */
    static boolean isStrict(Environment env) {
        return env.acceptsProfiles(Profiles.of("prod")) || !env.acceptsProfiles(Profiles.of("dev | test"));
    }

    private static byte[] key(List<String> problems, String name, String value, boolean prod) {
        if (value == null || value.isBlank()) {
            problems.add(name + " is not set");
            return null;
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(value.trim());
        } catch (IllegalArgumentException e) {
            problems.add(name + " is not valid base64");
            return null;
        }
        if (raw.length < 32) {
            problems.add(name + " must be at least 32 random bytes (openssl rand -base64 32)");
        }
        String text = new String(raw, StandardCharsets.ISO_8859_1);
        if (prod && (text.startsWith("DEV-ONLY") || text.startsWith("TEST-ONLY"))) {
            problems.add(name + " is a development/test key; generate a real one for production");
        }
        return raw;
    }
}
