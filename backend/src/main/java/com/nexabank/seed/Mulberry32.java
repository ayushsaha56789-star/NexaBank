package com.nexabank.seed;

/**
 * The mulberry32 generator used by the frontend mock (src/app/core/data/mock-data.ts).
 *
 * <p>A port of the JavaScript, kept bit for bit: Java {@code int} arithmetic wraps like
 * {@code |0} and {@code Math.imul}, and {@code >>>} on an {@code int} gives the same 32 bits.
 * With the same seed it returns the same sequence as the browser, so the server's demo
 * history matches the demo the app shows in mock mode.
 */
final class Mulberry32 {

    private int state;

    Mulberry32(int seed) {
        this.state = seed;
    }

    /** The next number in [0, 1), like the JS {@code r()}. */
    double next() {
        state += 0x6D2B79F5;
        int t = (state ^ (state >>> 15)) * (1 | state);
        t = (t + (t ^ (t >>> 7)) * (61 | t)) ^ t;
        return Integer.toUnsignedLong(t ^ (t >>> 14)) / 4294967296.0;
    }

    /** {@code Math.floor(r() * n)}: a whole number in [0, n). */
    int below(int n) {
        return (int) Math.floor(next() * n);
    }
}
