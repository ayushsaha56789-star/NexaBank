package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import com.nexabank.config.NexaProperties;

/**
 * The refresh-token cookie: HttpOnly (no script can read it), SameSite=Strict (never sent from
 * another site), Secure outside local development, and scoped to /api/v1/auth so ordinary API
 * calls never carry it. It lives as long as the session's absolute limit.
 */
@Component
public class RefreshCookies {

    private final NexaProperties.Cookie cfg;
    private final Clock clock;

    public RefreshCookies(NexaProperties props, Clock clock) {
        this.cfg = props.cookie();
        this.clock = clock;
    }

    public void write(HttpServletResponse response, String token, Instant sessionExpiresAt) {
        long seconds = Math.max(1, Duration.between(clock.instant(), sessionExpiresAt).toSeconds());
        response.addHeader(HttpHeaders.SET_COOKIE, base(token).maxAge(seconds).build().toString());
    }

    public void clear(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, base("").maxAge(0).build().toString());
    }

    /** The token from the request, or null if absent or not shaped like one of ours. */
    public String read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (cfg.name().equals(c.getName())) {
                String v = c.getValue();
                return v != null && v.matches("[A-Za-z0-9_-]{43}") ? v : null;
            }
        }
        return null;
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(cfg.name(), value)
                .httpOnly(true)
                .secure(cfg.secure())
                .sameSite("Strict")
                .path(cfg.path());
    }
}
