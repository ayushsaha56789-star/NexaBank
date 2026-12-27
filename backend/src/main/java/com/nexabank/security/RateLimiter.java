package com.nexabank.security;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.nexabank.common.ApiException;

/**
 * In-memory token buckets, one per (rule, key), for the traffic limits that {@link RateLimitFilter}
 * applies to every request: per IP on /auth, per signed-in user, per IP without a token. See
 * {@link TokenBucket} for the arithmetic.
 *
 * <p>Each API instance has its own, so with several instances behind a load balancer a client
 * gets that many times the allowance: enforce these at the gateway too. They are kept here
 * because they run on every request and a database write per request would cost more than it
 * protects. The limits that protect an account (per email, per user on MPIN and password checks)
 * are shared by every instance: see {@link SharedRateLimiter}. So are the lockouts.
 */
@Component
public class RateLimiter {

    /** Upper bound on tracked keys, so a flood of distinct keys can't exhaust memory. */
    private static final int MAX_KEYS = 200_000;

    private final Clock clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /**
     * Takes one token from the bucket. Returns 0 if allowed, otherwise how many seconds until a
     * token is free.
     */
    public long tryAcquire(String rule, String key, int perMinute) {
        if (perMinute <= 0 || key == null) {
            return 0;
        }
        long now = clock.millis();
        String id = rule + "|" + key;
        if (buckets.size() >= MAX_KEYS && !buckets.containsKey(id)) {
            evictIdle(now);
            if (buckets.size() >= MAX_KEYS) {
                // Fail closed for new keys rather than growing without bound.
                return 60;
            }
        }
        Bucket b = buckets.computeIfAbsent(id, k -> new Bucket(TokenBucket.full(perMinute, now)));
        return b.take(perMinute, now);
    }

    /** Like {@link #tryAcquire} but throws 429 with Retry-After. */
    public void check(String rule, String key, int perMinute) {
        long wait = tryAcquire(rule, key, perMinute);
        if (wait > 0) {
            throw ApiException.tooManyRequests(wait);
        }
    }

    /** Test hook: forget every bucket. */
    public void reset() {
        buckets.clear();
    }

    @Scheduled(fixedDelay = 60_000)
    void sweep() {
        evictIdle(clock.millis());
    }

    private void evictIdle(long now) {
        buckets.entrySet().removeIf(e -> e.getValue().idleSince(now) > 120_000);
    }

    private static final class Bucket {
        private TokenBucket state;

        Bucket(TokenBucket state) {
            this.state = state;
        }

        synchronized long take(int perMinute, long now) {
            TokenBucket.Taken taken = state.take(perMinute, now);
            state = taken.after();
            return taken.waitSeconds();
        }

        synchronized long idleSince(long now) {
            return now - state.lastMillis();
        }
    }
}
