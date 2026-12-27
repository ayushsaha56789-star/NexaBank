package com.nexabank.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

import com.nexabank.auth.SessionService;

/**
 * Turns a signature-checked JWT into a {@link CurrentUserAuthentication}, after checking in the
 * database that its session is live (not revoked, not idle or past its absolute limit) and its
 * user is active. Roles come from the database, not from the token.
 */
@Component
public class SessionJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final SessionService sessions;

    public SessionJwtAuthenticationConverter(SessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String userId = jwt.getSubject();
        String sessionId = jwt.getClaimAsString(JwtService.SESSION_CLAIM);
        CurrentUser user = sessions.authenticate(sessionId, userId)
                .orElseThrow(() -> new InvalidBearerTokenException("Session is not active"));
        return new CurrentUserAuthentication(user);
    }
}
