package dev.orderinvoicesync.outbox;

import java.time.Duration;

/** Exponential backoff: base, 2 x base, 4 x base ... capped at max. */
public final class Backoff {

    private Backoff() {
    }

    /** Delay before the next try, after the given number of failed attempts (1 = first failure). */
    public static Duration delay(int failedAttempts, Duration base, Duration max) {
        if (failedAttempts < 1) {
            throw new IllegalArgumentException("failedAttempts must be at least 1");
        }
        int exponent = Math.min(failedAttempts - 1, 30); // 2^30 x base is already far above any sensible max
        Duration delay = base.multipliedBy(1L << exponent);
        return delay.compareTo(max) > 0 ? max : delay;
    }
}
