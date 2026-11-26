# Error handling and reporting

The authoritative error identities live in [`contracts/errors/error-catalog.yaml`](../contracts/errors/error-catalog.yaml). Runtime code uses catalog-backed definitions; it must not parse the YAML on a request path or derive public errors from exception messages.

REST errors use `application/problem+json`. The response includes the stable `code`, `numericCode`, `errorName`, `source`, `requestId`, and timestamp fields. `correlationId` remains a v1 alias for `requestId`. Details and validation violations are bounded and safe.

Public responses never contain stack traces, exception classes, SQL, credentials, tokens, raw causes, or unrestricted rejected values. Expected 4xx errors are logged without stack traces. Unexpected 5xx, data-consistency, and terminal dependency failures log the internal cause once.

Metrics use exactly the bounded `service`, `code`, `errorName`, `category`, and `statusClass` labels. Request, trace, actor, institution, resource, host, message, locale, and free-form reason values are never metric dimensions. Traces carry bounded error identity and operation attributes while preserving W3C correlation.

Business events do not contain processing errors. Outbox, inbox, retry, and DLQ records may carry the stable error identity, failure class, attempts, next retry, terminal state, correlation ID, and trace context. When a terminal record has no valid correlation ID, durable quarantine metadata records `MISSING_CORRELATION_ID` instead of inventing identity or dropping the record. Fatal, cancellation, and interruption failures are not acknowledged. Replay requires MFA and an operator reason.

Operational runbooks are under [`operations/runbooks/errors`](operations/runbooks/errors). Use synthetic data in diagnostics and keep access reasons in audit storage only.
