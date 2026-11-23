package com.subhrodip.placementportal.runtime;

import java.time.Duration;
import java.time.Instant;

public record RetryState(int attempt, int maxAttempts, Instant nextAttemptAt, String lastErrorCode) {
    public RetryState {
        if (attempt < 0 || maxAttempts < 1 || attempt > maxAttempts || nextAttemptAt == null) {
            throw new IllegalArgumentException("retry state is invalid");
        }
    }

    public boolean exhausted() { return attempt >= maxAttempts; }

    public RetryState next(Instant now, String errorCode) {
        if (exhausted()) return this;
        int nextAttempt = attempt + 1;
        long seconds = Math.min(60, 1L << Math.min(nextAttempt - 1, 6));
        return new RetryState(nextAttempt, maxAttempts, now.plus(Duration.ofSeconds(seconds)), errorCode);
    }
}
