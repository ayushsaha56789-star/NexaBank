package com.nexabank.security;

import java.util.Set;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.nexabank.auth.Role;
import com.nexabank.common.ApiException;

/**
 * The signed-in caller, resolved from the access token and checked against the database on every
 * request: the session is live and the user is active. Inject it into a controller method with
 * {@code @AuthenticationPrincipal CurrentUser me}.
 *
 * <p>Every query for customer data is scoped by {@link #userId()}; ids in the path or body are
 * never trusted to say whose data it is.
 */
public record CurrentUser(String userId, String sessionId, Set<Role> roles) {

    public CurrentUser {
        roles = Set.copyOf(roles);
    }

    public boolean has(Role role) {
        return roles.contains(role);
    }

    /** The caller of the current request; throws 401 if there is none. */
    public static CurrentUser require() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.getPrincipal() instanceof CurrentUser u) {
            return u;
        }
        throw ApiException.unauthorized("UNAUTHENTICATED", "Please sign in again.");
    }
}
