package com.nexabank.security;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.nexabank.common.ApiException;

/**
 * In-memory token buckets, one per (rule, key): {@code perMinute} requests, refilled
 * continuously, so a client can burst to the limit and then gets one request every
 * {@code 60/perMinute} seconds.
 *
 * <p>This runs in one process. With several API instances behind a load balancer, put the
 * limits at the gateway (or move these buckets to Redis) so a client can't multiply its budget
 * by the number of instances. Account lockouts don't depend on this: they are kept in the
 * database.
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
        Bucket b = buckets.computeIfAbsent(id, k -> new Bucket(perMinute, now));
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
        private double tokens;
        private long last;

        Bucket(int capacity, long now) {
            this.tokens = capacity;
            this.last = now;
        }

        synchronized long take(int capacity, long now) {
            double perMs = capacity / 60_000.0;
            tokens = Math.min(capacity, tokens + Math.max(0, now - last) * perMs);
            last = Math.max(last, now);
            if (tokens >= 1) {
                tokens -= 1;
                return 0;
            }
            return Math.max(1, (long) Math.ceil((1 - tokens) / perMs / 1000.0));
        }

        synchronized long idleSince(long now) {
            return now - last;
        }
    }
}
