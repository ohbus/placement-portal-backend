# Dependency unavailable

Return the cataloged retryable dependency error, preserve the request ID, and do not disclose dependency names or connection details to callers. Confirm health checks, retry counters, and the oldest outbox age. Restore the dependency, then verify a successful probe and idempotent backlog drain.
