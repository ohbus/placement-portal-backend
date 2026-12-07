package com.subhrodip.placementportal.runtime

import java.time.Duration
import java.time.Instant

data class RetryState(val attempt: Int, val maxAttempts: Int, val nextAttemptAt: Instant, val lastErrorCode: String?) {
    init { require(attempt >= 0 && maxAttempts >= 1 && attempt <= maxAttempts) { "retry state is invalid" } }
    fun attempt() = attempt; fun maxAttempts() = maxAttempts; fun nextAttemptAt() = nextAttemptAt; fun lastErrorCode() = lastErrorCode
    fun exhausted() = attempt >= maxAttempts
    fun next(now: Instant, errorCode: String): RetryState {
        if (exhausted()) return this
        val nextAttempt = attempt + 1
        val seconds = minOf(60, 1L shl minOf(nextAttempt - 1, 6))
        return RetryState(nextAttempt, maxAttempts, now.plus(Duration.ofSeconds(seconds)), errorCode)
    }
}
