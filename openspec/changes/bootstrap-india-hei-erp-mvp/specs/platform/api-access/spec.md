# Spec Delta

## Purpose

Defines the stable public HTTP contract that lets authorized clients call the ERP safely, consistently, and predictably across tenant-scoped services.

## ADDED Requirements

### Requirement: Public APIs are versioned and correlated
The system SHALL expose public REST resources under `/api/v1`, validate JWTs at ingress, propagate correlation and W3C trace context, and keep gateway routing free of business state.

#### Scenario: Valid request
- **WHEN** an authorized client calls a versioned endpoint with a correlation ID
- **THEN** the gateway routes it, preserves the ID and trace context, and returns the service response

#### Scenario: Unsupported version
- **WHEN** a client calls an unknown API version
- **THEN** the system returns a structured problem response without invoking business state

### Requirement: Errors and pagination are consistent
The system SHALL return RFC 9457 problem details for validation, authentication, authorization, conflict, dependency, and rate-limit failures, and SHALL use stable cursor or page metadata for collection responses.

Collection page contracts SHALL permit `nextCursor` to be null on a final page.

#### Scenario: Invalid input
- **WHEN** a request omits a required field or contains an invalid identifier
- **THEN** the response identifies the invalid fields, includes a correlation ID, and does not persist partial data

#### Scenario: Reject an invalid page size
- **WHEN** an authorized client requests a collection with a page size outside the governed 1..100 range
- **THEN** the system returns a governed `PAGINATION_INVALID` problem and does not execute the collection query

#### Scenario: Paginate a scoped collection
- **WHEN** an authorized client requests a collection with a page size within the governed 1..100 range
- **THEN** the system returns only records in the resolved institution scope with continuation metadata

### Requirement: Retriable commands are idempotent
The system SHALL require `Idempotency-Key` for retriable state-changing commands and SHALL return the original response for an equivalent duplicate while rejecting a reused key with different intent.

#### Scenario: Duplicate command
- **WHEN** a client retries a completed command with the same key and request fingerprint
- **THEN** the original status and result are returned without a second business mutation

#### Scenario: Key conflict
- **WHEN** the same key is reused with a different request fingerprint
- **THEN** the system returns a conflict problem and performs no new mutation

### Requirement: Failures remain safe and observable
The system SHALL fail closed on missing institution resolution or authorization.
It SHALL expose appropriate dependency failures and emit request telemetry
without PII.

#### Scenario: Downstream transport failure
- **WHEN** the gateway cannot connect to or receive a response from a required platform dependency within the bounded client timeout
- **THEN** it returns a governed `DEPENDENCY_UNAVAILABLE` problem without exposing transport details or invoking a fallback

### Requirement: Rate limiting has finite state
The gateway SHALL apply bounded rate limiting with a finite per-instance key
budget and SHALL not claim cluster-wide enforcement from local state.

The in-memory gateway limiter SHALL evict expired windows and reject new keys
with a governed rate-limit problem when its finite budget is full. A shared
limiter is required before horizontal scaling; the per-instance implementation
shall not claim cluster-wide enforcement.

#### Scenario: Missing tenant context
- **WHEN** a tenant-owned request has no unambiguous institution from the token, path, or approved context
- **THEN** the request is denied with no cross-tenant lookup

#### Scenario: Contract compatibility
- **WHEN** an API change removes a response field or changes its meaning without a new version
- **THEN** REST contract validation fails before release and audit records identify the rejected contract change
