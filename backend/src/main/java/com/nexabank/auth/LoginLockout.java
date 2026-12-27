package com.nexabank.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.nexabank.config.NexaProperties;

/**
 * Failed-sign-in counting for emails that have no account, so that they lock after the same
 * number of tries as real accounts. Without it, "locks after 5 tries" versus "never locks"
 * would tell an attacker which emails are customers.
 *
 * <p>In memory and bounded (least recently used entries are dropped), as nothing here protects
 * an account: it only has to look the same from outside.
 */
@Component
public class LoginLockout {

    private static final int MAX_ENTRIES = 50_000;

    private final Clock clock;
    private final int maxFailures;
    private final Duration lockout;
    private final Map<String, Entry> entries = new LinkedHashMap<>(1024, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private static final class Entry {
        int failures;
        Instant lockedUntil;
    }

    public LoginLockout(Clock clock, NexaProperties props) {
        this.clock = clock;
        this.maxFailures = props.login().maxFailures();
        this.lockout = props.login().lockout();
    }

    /** Seconds left on the lock, or 0 if not locked. */
    public synchronized long lockedFor(String email) {
        Entry e = entries.get(email);
        Instant now = clock.instant();
        if (e == null || e.lockedUntil == null || !e.lockedUntil.isAfter(now)) {
            return 0;
        }
        return Math.max(1, Duration.between(now, e.lockedUntil).toSeconds());
    }

    /** Counts a failure; returns true if it locked the email (the count then restarts). */
    public synchronized boolean recordFailure(String email) {
        Instant now = clock.instant();
        Entry e = entries.computeIfAbsent(email, k -> new Entry());
        if (e.lockedUntil != null && !e.lockedUntil.isAfter(now)) {
            e.lockedUntil = null;
        }
        e.failures++;
        if (e.failures >= maxFailures) {
            e.failures = 0;
            e.lockedUntil = now.plus(lockout);
            return true;
        }
        return false;
    }

    /** Test hook. */
    public synchronized void reset() {
        entries.clear();
    }
}
