package com.nexabank.it;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.nexabank.auth.OtpMessage;
import com.nexabank.auth.OtpSender;

/**
 * The tests' mailbox: keeps the last code sent to each address, for the sign-ins whose code the
 * API never returns (staff).
 */
public class TestOtpInbox implements OtpSender {

    private final Map<String, String> last = new ConcurrentHashMap<>();

    @Override
    public void send(OtpMessage message) {
        last.put(message.email().toLowerCase(), message.code());
    }

    public Optional<String> lastCodeFor(String email) {
        return Optional.ofNullable(last.get(email.toLowerCase()));
    }
}
