package com.nexabank.auth;

import java.time.Instant;

/**
 * Creates a new customer's banking records (profile, first account and, in demo mode, the demo
 * data and MPIN). Called inside the registration transaction, right after the user row is
 * saved, so a failure rolls the whole registration back. Implemented in the seed package.
 */
public interface CustomerProvisioner {

    void provision(User user, Instant now);
}
