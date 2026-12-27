package com.nexabank.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.nexabank.common.ApiException;
import com.nexabank.common.ErrorBodies;
import com.nexabank.config.NexaProperties;

/**
 * Request throttling in the security chain, after the bearer token is checked:
 * <ul>
 *   <li>/api/v1/auth/**: per client IP ({@code auth-per-ip}), and registration additionally
 *       {@code register-per-ip}. Per-email login limits are applied in the auth service, which
 *       has parsed the body.
 *   <li>everything else, once signed in: per user ({@code api-per-user}); not signed in: per
 *       client IP ({@code anonymous-per-ip}), health checks excepted.
 * </ul>
 * Paths are matched as the authorization rules match them (decoded), so percent-encoding a
 * path can't move a request out of its limit.
 * Created by {@link SecurityConfig}, not a bean, so the servlet container doesn't also run it.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter limiter;
    private final NexaProperties.RateLimit limits;

    public RateLimitFilter(RateLimiter limiter, NexaProperties.RateLimit limits) {
        this.limiter = limiter;
        this.limits = limits;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String ip = request.getRemoteAddr();
        long wait = 0;
        if (SecurityConfig.AUTH_PATHS.matches(request)) {
            wait = limiter.tryAcquire("auth-ip", ip, limits.authPerIp());
            if (wait == 0 && SecurityConfig.REGISTER_PATHS.matches(request)) {
                wait = limiter.tryAcquire("register-ip", ip, limits.registerPerIp());
            }
        } else {
            Authentication a = SecurityContextHolder.getContext().getAuthentication();
            if (a != null && a.getPrincipal() instanceof CurrentUser u) {
                wait = limiter.tryAcquire("api-user", u.userId(), limits.apiPerUser());
            } else if (!SecurityConfig.HEALTH_PATHS.matches(request)) {
                wait = limiter.tryAcquire("anon-ip", ip, limits.anonymousPerIp());
            }
        }
        if (wait > 0) {
            ErrorBodies.write(request, response, ApiException.tooManyRequests(wait));
            return;
        }
        chain.doFilter(request, response);
    }
}
