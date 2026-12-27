package com.nexabank.auth;

/**
 * ACTIVE can sign in. LOCKED was locked by the bank (admin action) until unlocked; DISABLED is
 * closed for good. The temporary lockout after failed sign-ins is separate ({@code locked_until}).
 */
public enum UserStatus {
    ACTIVE, LOCKED, DISABLED
}
