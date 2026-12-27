package com.nexabank.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.nexabank.config.NexaProperties;

/**
 * The limits follow the path the dispatcher routes, not its spelling: percent-encoding a
 * segment must not move a sign-in attempt out of the sign-in limit.
 */
class RateLimitFilterTest {

    private static final NexaProperties.RateLimit LIMITS = new NexaProperties.RateLimit(3, 10, 2, 300, 10, 4);

    private final RateLimitFilter filter = new RateLimitFilter(
            new RateLimiter(Clock.fixed(Instant.parse("2026-12-27T10:00:00Z"), ZoneOffset.UTC)), LIMITS);

    @Test
    void anEncodedAuthPathCountsAgainstTheSignInLimit() throws Exception {
        assertThat(post("/api/v1/auth/login")).isEqualTo(200);
        assertThat(post("/api/v1/%61uth/login")).isEqualTo(200);
        assertThat(post("/api/v1/a%75th/otp/verify")).isEqualTo(200);
        assertThat(post("/api/v1/%61%75%74%68/login")).as("the fourth from one IP").isEqualTo(429);
    }

    @Test
    void anEncodedRegisterPathCountsAgainstTheRegistrationLimit() throws Exception {
        assertThat(post("/api/v1/auth/register/otp")).isEqualTo(200);
        assertThat(post("/api/v1/auth/%72egister")).isEqualTo(200);
        assertThat(post("/api/v1/auth/registe%72/verify")).isEqualTo(429);
    }

    @Test
    void callsWithoutATokenAreLimitedPerIpButHealthChecksAreNot() throws Exception {
        for (int i = 0; i < 4; i++) {
            assertThat(get("/api/v1/accounts")).isEqualTo(200);
        }
        assertThat(get("/api/v1/%61ccounts")).isEqualTo(429);
        for (int i = 0; i < 10; i++) {
            assertThat(get("/actuator/health/readiness")).isEqualTo(200);
        }
    }

    @Test
    void theBearerTokenIsIgnoredOnEncodedAuthPathsToo() {
        MockHttpServletRequest r = request("POST", "/api/v1/%61uth/refresh");
        r.addHeader("Authorization", "Bearer abc.def.ghi");
        assertThat(SecurityConfig.bearerResolver().resolve(r)).isNull();
        MockHttpServletRequest other = request("GET", "/api/v1/accounts");
        other.addHeader("Authorization", "Bearer abc.def.ghi");
        assertThat(SecurityConfig.bearerResolver().resolve(other)).isEqualTo("abc.def.ghi");
    }

    private int post(String uri) throws Exception {
        return run(request("POST", uri));
    }

    private int get(String uri) throws Exception {
        return run(request("GET", uri));
    }

    private int run(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    private static MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, uri);
        r.setRemoteAddr("203.0.113.7");
        return r;
    }
}
