package com.nexabank.auth;

import java.time.Duration;

/** A code to deliver. {@code purpose} is LOGIN or REGISTER. */
public record OtpMessage(String email, String firstName, String code, String purpose, Duration ttl) {

    @Override
    public String toString() {
        // Never print the code.
        return "OtpMessage[purpose=" + purpose + "]";
    }
}
