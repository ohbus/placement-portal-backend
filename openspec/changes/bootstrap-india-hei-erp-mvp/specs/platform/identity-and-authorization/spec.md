# Spec Delta

## Purpose

Defines how authenticated people and provider administrators become scoped application principals with enforceable, auditable permissions across institutions.

## ADDED Requirements

### Requirement: External principals are mapped safely
The system SHALL map a Keycloak OIDC issuer and subject to an application principal and SHALL NOT use email, Aadhaar, APAAR, roll number, or other mutable identifiers as the primary identity.

#### Scenario: First brokered login
- **WHEN** a valid token from the configured issuer contains an unseen issuer and subject
- **THEN** the system creates or links the principal only through an approved mapping and records the issuer and subject without treating email as identity

#### Scenario: Invalid token
- **WHEN** a token is expired, has the wrong issuer, or fails signature validation
- **THEN** the request is rejected before tenant or business data is resolved

### Requirement: Permissions combine capability and scope
The system SHALL authorize requests using capability, institution or organization scope, academic scope, and workflow authority, using locally available authorization projections.

#### Scenario: Deny cross-institution access
- **WHEN** a valid institution operator presents a permission for College A while requesting College B data
- **THEN** the request is denied with the hidden-resource error and the protected record's existence is not disclosed

#### Scenario: Enforce super-admin MFA
- **WHEN** a provider super-admin without a recent Keycloak MFA assurance attempts a global read or mutation
- **THEN** the request is denied until MFA is satisfied

#### Scenario: Require explicit recent MFA assurance
- **WHEN** a provider super-admin presents `acr`, a generic MFA flag, or any value other than `mfa_assurance=MFA_RECENT`
- **THEN** global access is denied and no alternate claim is treated as equivalent assurance

### Requirement: Security boundaries fail closed
The system SHALL apply deny-by-default authorization and SHALL fail closed at every trust boundary.

#### Scenario: Deny by default
- **WHEN** a protected request reaches a trust boundary without an established authorization decision
- **THEN** the request is denied before protected data is read or mutated

### Requirement: Security context is validated explicitly
The gateway and services SHALL validate JWT trust claims and request authorization context before protected access. JWT trust claims include issuer, subject, signature, algorithm, expiration, not-before, and configured audience. Authorization context includes scope, MFA, access reason, rate limits, inputs, pagination, replay, and idempotency.

#### Scenario: Validate protected context
- **WHEN** a protected request presents invalid token, scope, MFA, reason, rate-limit, input, pagination, replay, or idempotency context
- **THEN** the request is denied before protected access

### Requirement: JWT verification configuration is explicit
The gateway and platform-access service SHALL require configured, non-empty JWT issuer, JWKS URL, and API audience values. Production configuration SHALL fail startup when any value is absent; synthetic values MAY be supplied only by an explicitly selected local profile.

#### Scenario: Reject incomplete JWT configuration
- **WHEN** issuer, JWKS URL, or API audience configuration is missing outside the local profile
- **THEN** the service fails closed at startup and does not accept protected requests

### Requirement: Platform context precedes authorization
Direct `/api/v1` requests SHALL carry a valid UUID `X-Correlation-Id` and valid W3C
`traceparent` before authorization or audit. Only gateway ingress may generate
absent context.

#### Scenario: Reject context before protected work
- **WHEN** a direct platform `/api/v1` application request has missing or
  malformed context
- **THEN** it returns governed `MALFORMED_REQUEST` before identity,
  authorization, service, or audit work and does not replace or forward it

### Requirement: Security failures do not use permissive fallbacks
The system SHALL reject missing, invalid, stale, ambiguous, unavailable, or contradictory security context and SHALL NOT fall back to email or mutable identifiers, a default tenant, an unscoped principal, cached allow decisions, anonymous access, permissive configuration, or a successful prior authorization.

#### Scenario: Reject permissive fallback
- **WHEN** required security context is missing, stale, ambiguous, or contradictory
- **THEN** the request is denied and no identity, tenant, scope, cache, anonymous, configuration, or prior-decision fallback is used

### Requirement: Security denials are governed and auditable
Security-relevant denials SHALL use governed problem identities, bounded dependency timeouts, secret and PII minimization, and privacy-safe audit and trace metadata without revealing protected-resource existence.

#### Scenario: Missing security context
- **WHEN** a protected request has no valid issuer, subject, tenant context, scope, recent MFA, or required reason
- **THEN** the request is denied before business data is read or mutated and no permissive fallback is attempted

#### Scenario: Security dependency unavailable
- **WHEN** JWKS, authorization projection, audit persistence, or another required security dependency is unavailable or stale
- **THEN** the request fails closed with a governed dependency or authorization problem, and no broader access is granted

#### Scenario: Stale authorization projection
- **WHEN** any required authorization projection stream watermark is missing, stale, or cannot be read while an institution membership is checked
- **THEN** the membership check denies access and does not use the last known membership as an allow decision

#### Scenario: Partial projection freshness
- **WHEN** role and permission projection streams are fresh but the membership projection stream is stale
- **THEN** institution membership authorization is denied until every required authorization stream is fresh

#### Scenario: Conflicting identity or scope
- **WHEN** token claims, route context, local projection, or requested institution scope conflict
- **THEN** the request is denied, the conflict is recorded with privacy-safe correlation metadata, and no tenant data is disclosed

### Requirement: Authorization changes propagate reliably
The system SHALL publish versioned membership, role, and permission changes and SHALL apply them idempotently to service-local projections.

The implementation SHALL publish those changes on dedicated versioned identity topics and SHALL identify principals by issuer plus subject, never by email.

#### Scenario: Duplicate authorization event
- **WHEN** a service receives the same authorization event more than once
- **THEN** it applies the projection once and acknowledges duplicates without changing effective permissions

#### Scenario: Projection dependency recovery
- **WHEN** Kafka is unavailable during a role assignment
- **THEN** the authoritative assignment remains durable, propagation retries, and services expose stale-projection status without granting broader access

### Requirement: Authorization decisions are auditable and compatible
The system SHALL audit denials, global reads, exports, and mutations, emit metrics and W3C-correlated traces, and version authorization events compatibly.

#### Scenario: Audit a denial and export
- **WHEN** an operator is denied cross-tenant access or a super-admin exports data
- **THEN** the audit history records the actor, requested scope, result, reason where required, correlation ID, and trace ID without PII payloads

#### Scenario: Reject incompatible role contracts
- **WHEN** a permission projection removes a required field without a new schema version
- **THEN** compatibility checks reject the change before consumers are deployed

### Requirement: Review closure is delegated and iterative
The repository SHALL use delegation-first operation with at most six concurrent
subagents; the orchestrator SHALL independently verify the integrated result;
and Ponytail SHALL perform every first-pass review and verification. Every
Ponytail review finding is critically assessed; every valid Must/Should finding
is fixed; then the connected implementation and specs are re-reviewed; repeat
until Ponytail reports no Must/Should fixes and the result is ship-ready.

#### Scenario: Close a review cycle
- **WHEN** Ponytail reports review findings for connected implementation or
  specs
- **THEN** every finding is critically assessed, every valid Must/Should
  finding is fixed, and the connected implementation and specs are re-reviewed
  until no Must/Should fixes remain and the result is ship-ready
