package com.subhrodip.placementportal.errors;

public enum RetryPolicy {
    NEVER,
    RETRY_AFTER,
    REAUTHENTICATE,
    IDEMPOTENT_RETRY,
    RESYNC
}
