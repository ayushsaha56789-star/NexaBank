package com.nexabank.security;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.nexabank.config.NexaProperties;

/**
 * The API's security chain.
 *
 * <ul>
 *   <li>Stateless: no HTTP session, no form login, no basic auth. Every API call carries a
 *       bearer access token in the Authorization header (never in the URL).
 *   <li>CSRF tokens are off because ambient credentials are not used for the API: the access
 *       token is not a cookie. The only cookie, the refresh token, is SameSite=Strict, scoped to
 *       /api/v1/auth, and its endpoints also require {@code X-Requested-With: NexaBank} and a
 *       trusted Origin (see the auth controller).
 *   <li>Authorization by role, deny by default: customer APIs need CUSTOMER, /api/v1/admin/**
 *       needs SUPPORT or ADMIN (lock/unlock and the audit log need ADMIN, by method security),
 *       anything not listed is refused.
 *   <li>Object-level authorization is in the services: every query is scoped by the caller's
 *       user id, and someone else's id answers 404.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * The sign-in endpoints, matched the way the authorization rules and the dispatcher match a
     * path: per decoded segment. Matching the raw URI instead would let {@code /api/v1/%61uth/login},
     * which the dispatcher routes to login, skip the sign-in rate limit.
     */
    static final RequestMatcher AUTH_PATHS = path("/api/v1/auth/**");
    static final RequestMatcher REGISTER_PATHS = path("/api/v1/auth/register/**");
    static final RequestMatcher HEALTH_PATHS = path("/actuator/health/**");

    private static RequestMatcher path(String pattern) {
        return PathPatternRequestMatcher.withDefaults().matcher(pattern);
    }

    @Bean
    JwtDecoder jwtDecoder(JwtService jwt) {
        return jwt.decoder();
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, JwtDecoder decoder, SessionJwtAuthenticationConverter converter,
            RateLimiter limiter, NexaProperties props) throws Exception {
        JsonSecurityHandlers handlers = new JsonSecurityHandlers();

        http.csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        if (props.corsEnabled()) {
            http.cors(c -> c.configurationSource(corsSource(props)));
        } else {
            http.cors(AbstractHttpConfigurer::disable);
        }

        http.headers(h -> h
                .contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"))
                .frameOptions(f -> f.deny())
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31_536_000))
                .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy",
                        "camera=(), microphone=(), geolocation=(), payment=()"))
                .addHeaderWriter(new StaticHeadersWriter("Cross-Origin-Resource-Policy", "same-origin"))
                .addHeaderWriter(new StaticHeadersWriter("Cross-Origin-Opener-Policy", "same-origin")));

        http.authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.POST,
                        "/api/v1/auth/login", "/api/v1/auth/otp/verify", "/api/v1/auth/otp/resend",
                        "/api/v1/auth/register/otp", "/api/v1/auth/register/verify", "/api/v1/auth/register",
                        "/api/v1/auth/refresh", "/api/v1/auth/logout").permitAll()
                .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                        "/actuator/health/readiness").permitAll()
                .requestMatchers("/error").permitAll()
                // Own credentials and devices: any signed-in user, staff included.
                .requestMatchers(HttpMethod.PUT, "/api/v1/me/password").authenticated()
                .requestMatchers("/api/v1/me/sessions", "/api/v1/me/sessions/**").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/me").authenticated()
                .requestMatchers("/api/v1/admin/**").hasAnyRole("SUPPORT", "ADMIN")
                .requestMatchers("/api/v1/**").hasRole("CUSTOMER")
                .anyRequest().denyAll());

        http.oauth2ResourceServer(o -> o
                .bearerTokenResolver(bearerResolver())
                .jwt(j -> j.decoder(decoder).jwtAuthenticationConverter(converter))
                .authenticationEntryPoint(handlers)
                .accessDeniedHandler(handlers));

        http.exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers));

        http.addFilterAfter(new RateLimitFilter(limiter, props.rateLimit()), BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    /**
     * Reads the bearer token from the Authorization header only, and not at all on /auth/
     * endpoints: those are public or cookie-based, and an expired access token sent along with
     * a refresh must not turn the refresh into a 401.
     */
    static BearerTokenResolver bearerResolver() {
        DefaultBearerTokenResolver header = new DefaultBearerTokenResolver();
        header.setAllowUriQueryParameter(false);
        header.setAllowFormEncodedBodyParameter(false);
        return (HttpServletRequest request) -> AUTH_PATHS.matches(request) ? null : header.resolve(request);
    }

    private static CorsConfigurationSource corsSource(NexaProperties props) {
        CorsConfiguration c = new CorsConfiguration();
        c.setAllowedOrigins(props.allowedOrigins());
        c.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
        c.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Step-Up-Token",
                "X-Requested-With"));
        c.setExposedHeaders(List.of("X-Request-Id", "Retry-After", "Idempotent-Replayed"));
        c.setAllowCredentials(true);
        c.setMaxAge(600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", c);
        return source;
    }
}
