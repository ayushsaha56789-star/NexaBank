package com.nexabank.audit;

import java.time.Clock;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.common.ClientInfo;
import com.nexabank.security.CurrentUser;

/**
 * Writes the security and money audit trail.
 *
 * <p>{@link #record} joins the caller's transaction, so an audited change and its audit row
 * commit together (or neither does). {@link #recordIndependently} commits on its own and is for
 * outcomes whose surrounding transaction is about to roll back (a refused attempt).
 *
 * <p>Details hold ids, masked values and amounts only: never passwords, PINs, codes, tokens,
 * card numbers or full PANs. Control characters are stripped so a value can't forge log lines.
 */
@Service
public class AuditService {

    public static final String SUCCESS = "SUCCESS";
    public static final String FAILURE = "FAILURE";
    public static final String DENIED = "DENIED";

    private final AuditRepository repo;
    private final Clock clock;

    public AuditService(AuditRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    /** Audits an action by the signed-in caller (actor and session from the security context). */
    @Transactional(propagation = Propagation.REQUIRED)
    public void record(String action, String outcome, String subjectUserId, String details) {
        CurrentUser me = caller();
        save(action, outcome, me == null ? null : me.userId(), subjectUserId, me == null ? null : me.sessionId(),
                details);
    }

    /** Audits an action with an explicit actor and session (sign-in, before there is a principal). */
    @Transactional(propagation = Propagation.REQUIRED)
    public void recordAs(String action, String outcome, String actorUserId, String subjectUserId, String sessionId,
            String details) {
        save(action, outcome, actorUserId, subjectUserId, sessionId, details);
    }

    /** Like {@link #recordAs} but in its own transaction, so it survives a rollback of the caller's. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependently(String action, String outcome, String actorUserId, String subjectUserId,
            String sessionId, String details) {
        save(action, outcome, actorUserId, subjectUserId, sessionId, details);
    }

    private void save(String action, String outcome, String actorUserId, String subjectUserId, String sessionId,
            String details) {
        ClientInfo client = ClientInfo.current();
        repo.save(new AuditEvent(clock.instant(), action, outcome, actorUserId, subjectUserId, sessionId,
                client.ip(), client.userAgent(), clip(client.requestId(), 36), clean(details)));
    }

    private static CurrentUser caller() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a != null && a.getPrincipal() instanceof CurrentUser u ? u : null;
    }

    static String clean(String details) {
        if (details == null) {
            return null;
        }
        String s = details.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ");
        return clip(s, 1000);
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
