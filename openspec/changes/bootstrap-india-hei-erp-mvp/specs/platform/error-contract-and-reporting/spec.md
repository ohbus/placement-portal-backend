# Spec Delta

## Purpose

Defines stable error identity and safe reporting across HTTP, messaging, and operational boundaries.

## ADDED Requirements

### Requirement: Public errors use governed identities
The system SHALL use immutable catalog-backed error definitions with a six-digit numeric code, stable error name, coarse code, safe detail, HTTP status, severity, retry policy, disclosure policy, source, owner, supported transport, and runbook metadata. The catalog SHALL validate REST, messaging, startup, scheduled-task, and dependency-failure policies. Runtime request handling SHALL NOT parse the catalog or derive identities from exception messages.

#### Scenario: Return a public problem
- **WHEN** a gateway or platform-access boundary emits a failure
- **THEN** it returns `application/problem+json` containing `type`, `title`, `status`, `code`, `numericCode`, `errorName`, `source`, `requestId`, `detail`, `timestamp`, and `correlationId`, with v1 `correlationId` equal to `requestId`

### Requirement: Public error data is safe and bounded
The system SHALL exclude stack traces, exception classes, causes, SQL, credentials, tokens, raw payloads, unrestricted exception text, and unredacted rejected values. Validation violations SHALL be bounded, deterministic, and sanitized.

#### Scenario: Unexpected failure
- **WHEN** an unregistered or unexpected exception crosses a boundary
- **THEN** it maps to `UNEXPECTED_INTERNAL_ERROR`, retains the cause only in internal diagnostics, and exposes no cause details publicly

### Requirement: Error reporting preserves privacy
The system SHALL log stable error identity and bounded correlation metadata, record internal causes once only for unexpected or terminal failures, and use bounded metric labels that exclude request, trace, actor, institution, resource, host, message, locale, and reason values. Traces SHALL contain bounded error identity and operation attributes.

#### Scenario: Report an authorization denial
- **WHEN** a cross-tenant or MFA authorization check fails
- **THEN** the response and telemetry use the catalog identity without exposing protected resource existence, token contents, or free-form access reasons

### Requirement: Critical error decisions are exhaustively verified
Executable modules SHALL enforce 100% branch coverage for governed error
mapping, retry classification, and disclosure/redaction decisions. Generated
code and unavoidable framework bootstrap MAY be excluded; catalog, mapping,
sanitization, persistence, security, and adapter code SHALL NOT be excluded.

#### Scenario: Reject an uncovered error decision
- **WHEN** a change leaves any error-mapping, retry, or disclosure decision
  branch unexecuted
- **THEN** coverage verification fails `make check` and CI and publishes the
  module's HTML/XML coverage reports and threshold summary

### Requirement: Operational failures have explicit retry semantics
The system SHALL classify transient, malformed, permanent, duplicate, retry-exhausted, parking, fatal, and cancellation outcomes. Outbox, inbox, retry, and DLQ metadata MAY carry error identity, failure class, attempts, next retry, terminal state, correlation ID, and W3C trace context, but business events SHALL NOT carry processing errors. Fatal, cancellation, and interruption failures SHALL NOT be acknowledged.

#### Scenario: Recover from broker outage
- **WHEN** Kafka is unavailable during durable topology publication
- **THEN** the mutation remains committed, the outbox records a retryable catalog identity, bounded retry resumes after recovery, and duplicate publication cannot create a second business effect

#### Scenario: Audit persistence is unavailable
- **WHEN** platform-access cannot read or write the audit store during a governed operation
- **THEN** it fails closed with `DATABASE_UNAVAILABLE`, returns HTTP 503 with the catalog retry policy, and does not return the protected result
- **AND** internal diagnostics contain only the catalog identity and valid correlation metadata, never exception text or a stack trace

#### Scenario: Authorization persistence is unavailable
- **WHEN** platform-access cannot read or write authorization state or projection data
- **THEN** it fails closed with `DATABASE_UNAVAILABLE` or the governed dependency identity, retries only through the declared policy, and grants no access

### Requirement: Unexpected boundary failures are governed
The system SHALL map uncataloged framework or application exceptions at gateway and platform-access boundaries to `UNEXPECTED_INTERNAL_ERROR`, log the cause once internally, and never expose exception text, stack traces, SQL, credentials, tokens, or raw payloads.

#### Scenario: Framework failure crosses a boundary
- **WHEN** an unexpected exception reaches an HTTP boundary
- **THEN** the response remains a canonical problem document and internal diagnostics retain only bounded, privacy-safe correlation and error identity

### Requirement: Security failures never fall back open
The system SHALL treat missing, invalid, stale, ambiguous, or unavailable security configuration and dependencies as denial conditions. Error handlers, client retries, cached projections, default scopes, default identities, and framework fallback handlers SHALL NOT convert a security failure into anonymous access, a broader scope, a successful response, or a retry that bypasses the original authorization requirements.

#### Scenario: Authorization dependency failure
- **WHEN** token verification, authorization projection, MFA assurance, tenant resolution, audit persistence, or required security configuration cannot be established
- **THEN** the operation returns a governed denial or dependency problem, preserves safe correlation metadata, and performs no protected read or mutation

### Requirement: Context errors are governed
The system SHALL validate request context and reject invalid direct-platform
context before service or audit work. Only gateway ingress may generate and
propagate absent context.
Because the RFC 9457 v1 response contract requires `requestId` and
`correlationId`, a rejection with no valid request correlation may use a
separately generated response-only identifier; that identifier SHALL NOT be
forwarded, audited, authorized, or used for business work.

#### Scenario: Generate context at gateway ingress
- **WHEN** gateway ingress receives a request without `X-Correlation-Id` or
  `traceparent`
- **THEN** it generates valid values there and forwards those values

#### Scenario: Reject malformed gateway context
- **WHEN** gateway ingress receives a malformed `X-Correlation-Id` or
  `traceparent`
- **THEN** it returns governed `MALFORMED_REQUEST` without replacing or
  forwarding the invalid context

#### Scenario: Reject malformed platform context
- **WHEN** a direct platform `/api/v1` application request has missing or
  malformed context
- **THEN** it returns governed `MALFORMED_REQUEST` before service or audit work
  without replacing or forwarding the invalid context

### Requirement: Review closure is delegated and iterative
The repository SHALL use delegation-first operation. It SHALL spawn as many
concurrent subagents as necessary to parallelize independent in-scope work,
keep delegated write scopes disjoint, and have the orchestrator independently
verify the integrated result. Ponytail SHALL perform every first-pass review
and verification. Every finding SHALL be critically assessed; each valid
Must/Should finding SHALL be fixed before re-review.

#### Scenario: Close a review cycle
- **WHEN** Ponytail reports review findings for connected implementation or
  specs
- **THEN** every finding is critically assessed, every valid Must/Should
  finding is fixed, and the connected implementation and specs are re-reviewed
  until no Must/Should fixes remain and the result is ship-ready
