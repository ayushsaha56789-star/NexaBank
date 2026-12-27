package com.nexabank.auth;

import java.time.Clock;
import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.Ids;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.CryptoService;
import com.nexabank.security.CurrentUser;

/**
 * Step-up tokens: proof that the customer typed their MPIN within the last two minutes, in this
 * session, for one purpose. A token is 256 random bits, stored as SHA-256, and single use.
 *
 * <p>Endpoints that move money or show card secrets call {@link #consume} before doing the work,
 * with the {@code X-Step-Up-Token} header. Consuming is one atomic UPDATE in its own
 * transaction, so two requests with the same token can't both pass, and a token spent on a
 * request that then fails (say, insufficient funds) stays spent.
 */
@Service
public class StepUpService {

    public static final String HEADER = "X-Step-Up-Token";

    private final StepUpTokenRepository tokens;
    private final AuditService audit;
    private final Clock clock;
    private final NexaProperties.StepUp cfg;

    public StepUpService(StepUpTokenRepository tokens, AuditService audit, Clock clock, NexaProperties props) {
        this.tokens = tokens;
        this.audit = audit;
        this.clock = clock;
        this.cfg = props.stepUp();
    }

    /** Issues a token. Runs in the caller's transaction (the MPIN check). */
    @Transactional(propagation = Propagation.MANDATORY)
    public AuthViews.StepUpView issue(String userId, String sessionId, StepUpPurpose purpose, Instant now) {
        String raw = Ids.secret(32);
        tokens.save(new StepUpToken(CryptoService.sha256Hex(raw), userId, sessionId, purpose.name(), now,
                now.plus(cfg.ttl())));
        return new AuthViews.StepUpView(raw, cfg.ttl().toSeconds());
    }

    /**
     * Spends the caller's token for {@code purpose}, or throws 403 STEP_UP_REQUIRED. Commits on
     * its own, before the guarded work starts.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void consume(CurrentUser me, StepUpPurpose purpose, String rawToken) {
        boolean ok = rawToken != null && rawToken.length() >= 40 && rawToken.length() <= 64
                && rawToken.matches("[A-Za-z0-9_-]+")
                && tokens.consume(CryptoService.sha256Hex(rawToken), me.userId(), me.sessionId(), purpose.name(),
                        clock.instant()) == 1;
        if (!ok) {
            // Its own transaction: this one rolls back with the exception.
            audit.recordIndependently(AuditActions.STEP_UP_REFUSED, AuditService.DENIED, me.userId(), me.userId(),
                    me.sessionId(), "purpose " + purpose.name() + (rawToken == null ? ", no token" : ", token not valid"));
            throw AuthErrors.stepUpRequired();
        }
    }
}
