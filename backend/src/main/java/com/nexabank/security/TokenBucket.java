package com.nexabank.security;

/**
 * The arithmetic of a rate limit, shared by {@link RateLimiter} (in memory) and
 * {@link SharedRateLimiter} (in the database): a bucket of up to {@code perMinute} tokens,
 * refilled continuously at {@code perMinute} a minute, one token per request. A client can
 * burst to the limit and then gets one request every {@code 60/perMinute} seconds.
 *
 * @param tokens     tokens left, from 0 to the limit
 * @param lastMillis when it was last used, in epoch milliseconds
 */
record TokenBucket(double tokens, long lastMillis) {

    static TokenBucket full(int perMinute, long now) {
        return new TokenBucket(perMinute, now);
    }

    /**
     * One request at {@code now}: the bucket afterwards, and 0 if the request is allowed or
     * else how many seconds until a token is free.
     */
    Taken take(int perMinute, long now) {
        double perMs = perMinute / 60_000.0;
        double refilled = Math.min(perMinute, tokens + Math.max(0, now - lastMillis) * perMs);
        // Never backwards: another instance's clock may be a little ahead of this one.
        long last = Math.max(lastMillis, now);
        if (refilled >= 1) {
            return new Taken(new TokenBucket(refilled - 1, last), 0);
        }
        long wait = Math.max(1, (long) Math.ceil((1 - refilled) / perMs / 1000.0));
        return new Taken(new TokenBucket(refilled, last), wait);
    }

    record Taken(TokenBucket after, long waitSeconds) {
    }
}
