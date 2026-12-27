package com.nexabank.auth;

/**
 * What a user may do. Stored in user_roles, loaded from the database on every request (never
 * taken from the token), and exposed to Spring Security as ROLE_x authorities.
 *
 * <ul>
 *   <li>CUSTOMER: their own banking data under /api/v1/**.
 *   <li>SUPPORT: read-only staff tools under /api/v1/admin/** (masked customer data, sessions).
 *   <li>ADMIN: SUPPORT plus locking and unlocking users and reading the audit log.
 * </ul>
 */
public enum Role {
    CUSTOMER, SUPPORT, ADMIN
}
