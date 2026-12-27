package com.nexabank.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The rate-limit arithmetic both limiters use. */
class TokenBucketTest {

    private static final long T0 = 1_800_000_000_000L;

    @Test
    void aFullBucketAllowsABurstToTheLimitThenAsksForTheRefillTime() {
        TokenBucket b = TokenBucket.full(10, T0);
        for (int i = 0; i < 10; i++) {
            TokenBucket.Taken t = b.take(10, T0);
            assertThat(t.waitSeconds()).as("request %d", i + 1).isZero();
            b = t.after();
        }
        TokenBucket.Taken refused = b.take(10, T0);
        // One token every 6 seconds at 10 a minute.
        assertThat(refused.waitSeconds()).isEqualTo(6);
        assertThat(refused.after().tokens()).isZero();
    }

    @Test
    void tokensComeBackContinuouslyUpToTheLimit() {
        TokenBucket empty = new TokenBucket(0, T0);
        assertThat(empty.take(10, T0 + 3_000).waitSeconds()).as("half a token after 3 s").isEqualTo(3);
        assertThat(empty.take(10, T0 + 6_000).waitSeconds()).as("a whole one after 6 s").isZero();

        TokenBucket.Taken later = empty.take(10, T0 + 3_600_000);
        assertThat(later.waitSeconds()).isZero();
        assertThat(later.after().tokens()).as("an hour idle refills to the limit, no further").isEqualTo(9);
    }

    @Test
    void aClockBehindTheLastUseNeitherRefillsNorMovesItBack() {
        // Another instance, whose clock is a second behind, uses the bucket next.
        TokenBucket.Taken t = new TokenBucket(0.5, T0).take(10, T0 - 1_000);
        assertThat(t.waitSeconds()).isEqualTo(3);
        assertThat(t.after().tokens()).isEqualTo(0.5);
        assertThat(t.after().lastMillis()).isEqualTo(T0);
    }

    @Test
    void aLowerLimitCapsWhatAFullerBucketHolds() {
        TokenBucket.Taken t = new TokenBucket(30, T0).take(10, T0);
        assertThat(t.waitSeconds()).isZero();
        assertThat(t.after().tokens()).isEqualTo(9);
    }
}
