package com.nexabank.auth;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Component;

import com.nexabank.config.NexaProperties;

/**
 * Cross-site request checks for the auth endpoints, the only ones a browser sends a cookie to.
 *
 * <ul>
 *   <li>Every auth POST: a browser's {@code Origin}, when sent, must be one of
 *       {@code nexa.app-origins}, and {@code Sec-Fetch-Site: cross-site} is refused. This stops
 *       other sites from driving sign-in or registration through a visitor's browser.
 *   <li>Refresh and sign-out, which use the cookie, also need {@code X-Requested-With:
 *       NexaBank}. A cross-site form can't set a custom header, and a cross-site script can't
 *       either without a CORS preflight that the server refuses.
 * </ul>
 * Together with the SameSite=Strict cookie this is defence in depth against CSRF.
 */
@Component
public class AuthRequestGuard {

    public static final String CSRF_HEADER = "X-Requested-With";
    public static final String CSRF_VALUE = "NexaBank";

    private final Set<String> origins;

    public AuthRequestGuard(NexaProperties props) {
        this.origins = props.allowedOrigins().stream().map(AuthRequestGuard::normalize).collect(Collectors.toSet());
    }

    public void checkOrigin(HttpServletRequest request) {
        String site = request.getHeader("Sec-Fetch-Site");
        if (site != null && "cross-site".equalsIgnoreCase(site.trim())) {
            throw AuthErrors.csrf();
        }
        String origin = request.getHeader("Origin");
        if (origin != null && !origins.contains(normalize(origin))) {
            throw AuthErrors.csrf();
        }
    }

    public void checkCookieRequest(HttpServletRequest request) {
        checkOrigin(request);
        if (!CSRF_VALUE.equals(request.getHeader(CSRF_HEADER))) {
            throw AuthErrors.csrf();
        }
    }

    private static String normalize(String origin) {
        String o = origin.trim().toLowerCase(Locale.ROOT);
        return o.endsWith("/") ? o.substring(0, o.length() - 1) : o;
    }
}
