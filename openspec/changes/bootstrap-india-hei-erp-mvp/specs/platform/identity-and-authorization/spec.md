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
- **THEN** the request is denied and the protected record is not disclosed

#### Scenario: Enforce super-admin MFA
- **WHEN** a provider super-admin without a recent Keycloak MFA assurance attempts a global read or mutation
- **THEN** the request is denied until MFA is satisfied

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
