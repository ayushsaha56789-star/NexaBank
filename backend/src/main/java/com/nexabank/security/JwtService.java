package com.nexabank.security;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nexabank.config.NexaProperties;

/**
 * Access tokens: HS256 JWTs that live 15 minutes and carry only ids:
 * {@code sub} (user id), {@code sid} (session id), {@code jti}, {@code iss}, {@code aud},
 * {@code iat}, {@code nbf}, {@code exp}. Roles are not in the token: they are read from the
 * database on every request, so a role change or a lock applies at once.
 *
 * <p>The decoder accepts HS256 only (no "none", no RS/HS confusion), the expected
 * {@code typ}, issuer and audience, and a 30-second clock skew.
 */
@Service
public class JwtService {

    public static final String SESSION_CLAIM = "sid";
    private static final JOSEObjectType TYPE = new JOSEObjectType("at+jwt");

    private final NexaProperties.Jwt cfg;
    private final Clock clock;
    private final byte[] key;
    private final JwtDecoder decoder;

    public record Issued(String token, Instant expiresAt, long expiresInSeconds) {
    }

    public JwtService(NexaProperties props, Clock clock) {
        this.cfg = props.jwt();
        this.clock = clock;
        this.key = CryptoService.decodeKey("nexa.jwt.secret", cfg.secret());
        SecretKey secretKey = new SecretKeySpec(key, "HmacSHA256");
        NimbusJwtDecoder d = NimbusJwtDecoder.withSecretKey(secretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .jwtProcessorCustomizer(p -> p.setJWSTypeVerifier(
                        new com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier<>(TYPE)))
                .build();
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(cfg.clockSkew());
        timestamps.setClock(clock);
        validators.add(timestamps);
        validators.add(new JwtIssuerValidator(cfg.issuer()));
        validators.add(new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(cfg.audience())));
        validators.add(new JwtClaimValidator<String>("sub", sub -> sub != null && !sub.isBlank()));
        validators.add(new JwtClaimValidator<String>(SESSION_CLAIM, sid -> sid != null && !sid.isBlank()));
        validators.add(new JwtClaimValidator<Instant>("exp", exp -> exp != null));
        validators.add(jwt -> {
            Instant iat = jwt.getIssuedAt();
            Instant exp = jwt.getExpiresAt();
            boolean ok = iat != null && exp != null
                    && !exp.isAfter(iat.plus(cfg.accessTtl()).plusSeconds(1));
            return ok ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Bad token lifetime", null));
        });
        d.setJwtValidator(new DelegatingOAuth2TokenValidator<>(validators));
        this.decoder = d;
    }

    public Issued issue(String userId, String sessionId) {
        Instant now = clock.instant();
        Instant exp = now.plus(cfg.accessTtl());
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(cfg.issuer())
                .audience(cfg.audience())
                .subject(userId)
                .claim(SESSION_CLAIM, sessionId)
                .jwtID(UUID.randomUUID().toString())
                .issueTime(java.util.Date.from(now))
                .notBeforeTime(java.util.Date.from(now))
                .expirationTime(java.util.Date.from(exp))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(TYPE).build(), claims);
        try {
            jwt.sign(new MACSigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign the access token", e);
        }
        return new Issued(jwt.serialize(), exp, cfg.accessTtl().toSeconds());
    }

    public JwtDecoder decoder() {
        return decoder;
    }
}
