# Spec Delta

## Purpose

Defines the provider administration surface for institution topology, identity metadata, operational health, audit, and KPI visibility without owning academic truth.

## ADDED Requirements

### Requirement: The executable control plane exposes implemented provider operations
The executable slice SHALL provide authorized provider APIs for institution topology and audit search. IdP configuration metadata, service health, Kafka and DLQ status, KPI views, dashboard links, and the provider SPA remain future provider-administration work and SHALL NOT be advertised as executable HTTP operations until their runtime owners exist.

#### Scenario: Keep future provider operations out of the executable API
- **WHEN** a client inspects the current executable OpenAPI contract
- **THEN** it finds only implemented provider routes, while future health, broker/DLQ, KPI, dashboard, IdP, and SPA capabilities remain outside the executable route set

### Requirement: Executable contracts identify only implemented ownership
The executable OpenAPI SHALL contain only routes backed by the current runtime. Ownership declarations for future commands SHALL carry `status: FUTURE` and `contractOnly: true`; implemented topology commands and emitted topology events SHALL have explicit platform-access ownership entries.

#### Scenario: Reconcile executable routes and ownership maps
- **WHEN** the contract and ownership maps are checked together
- **THEN** institution, campus, department, and relationship topology commands and events are mapped to platform-access-service, while unavailable business and replay commands remain future-only

#### Scenario: Reject academic mutation
- **WHEN** a control-plane user attempts to edit marks or attendance through the provider UI
- **THEN** the system exposes no such mutation and the API rejects the unsupported operation

### Requirement: Admin access is globally privileged but controlled
The system SHALL require the provider super-admin role and MFA for global administration, require a reason for cross-tenant reads and mutations, and display the active institution scope. The first executable slice does not expose an HTTP export operation; export authorization and artifact behavior remain future-facing contract work.

#### Scenario: Tenant isolation in the UI
- **WHEN** an institution operator signs in
- **THEN** the control plane shows only permitted institution and organization data and hides global controls

#### Scenario: Missing reason
- **WHEN** a super-admin attempts a cross-tenant read or mutation without a reason
- **THEN** the operation is denied and no data is returned or changed

### Requirement: The packaged SPA serves safely
The system SHALL serve the production SPA with index fallback only for non-API, non-health, non-metrics, and non-static-asset paths, while preserving API and asset error semantics.

#### Scenario: Deep link
- **WHEN** an authorized user loads a control-plane route directly
- **THEN** the SPA entry point is returned without intercepting `/api`, `/health`, `/metrics`, or a missing asset

#### Scenario: Duplicate admin command
- **WHEN** the admin UI retries a topology command with the same idempotency key
- **THEN** the original result is shown once and the audit trail contains one mutation

### Requirement: Admin operations are observable and contract-checked
The system SHALL generate the admin client from the checked-in REST contract and SHALL emit audit events, metrics, and traces for searches, mutations, health views, and failed dependency calls. The versioned export-artifact schema remains future-facing until a durable export runtime exists.

#### Scenario: Contract or dependency failure
- **WHEN** a generated client is incompatible or Kafka health cannot be read
- **THEN** CI rejects incompatible contracts or the UI shows a correlated dependency error without exposing secrets, and the event/schema version remains explicit

### Requirement: Global access evidence is searchable and schema-compatible
The system SHALL expose `GET /api/v1/admin/audit` for provider-global audit search with required bounded time range, stable cursor pagination, and a maximum page size of 100.

#### Scenario: Search within bounded pagination
- **WHEN** a provider-global audit search supplies valid time bounds and cursor pagination
- **THEN** the system returns results from `GET /api/v1/admin/audit` with a page size no greater than 100

### Requirement: Global audit search is safely scoped
Audit search SHALL cover implemented provider-global reads, mutations, and denials and SHALL support filtering by actor issuer and subject, action, outcome, institution scope, request correlation, and W3C trace context. Future export evidence is outside this executable slice.

#### Scenario: Filter global evidence
- **WHEN** a provider super-admin searches global audit evidence by actor, action, outcome, institution scope, correlation, or W3C trace context
- **THEN** matching implemented provider-global reads, mutations, or denials are searchable

### Requirement: Audit responses are safe and explicitly scoped
Global records SHALL carry `GLOBAL_PROVIDER`; institution records SHALL carry `INSTITUTION`. Audit responses SHALL expose only safe identifiers and operational metadata.

#### Scenario: Exclude sensitive audit fields
- **WHEN** audit evidence is returned
- **THEN** raw tokens, reasons, email addresses, names, and other personal-data payloads are excluded

#### Scenario: Audit topology reads and denials
- **WHEN** a topology list succeeds or a scoped topology request is denied
- **THEN** the corresponding success or denial is append-only audit evidence with correlation, trace context, actor issuer/subject, and an explicit institution scope

#### Scenario: Preserve unknown legacy scope
- **WHEN** a pre-search audit row has no reliable scope classification
- **THEN** migration does not classify it as `GLOBAL_PROVIDER`, and search excludes it until it is explicitly classified

### Requirement: HTTP privacy operations are deferred from the executable slice
The first executable platform slice SHALL NOT advertise or expose privacy HTTP operations, including `POST /api/v1/admin/privacy/requests/{requestId}/export`. The versioned privacy schemas, including `contracts/privacy/v1/export-artifact.schema.json`, remain future-facing and SHALL be used if a later OpenSpec change adds a durable privacy runtime.

#### Scenario: Export is not publicly available
- **WHEN** a client attempts to call the deferred HTTP export operation
- **THEN** the operation and all other privacy HTTP operations are absent from the executable OpenAPI contract and no privacy data is returned

#### Scenario: Search a global operation
- **WHEN** a provider super-admin with MFA searches for a cross-tenant operation by actor, action, outcome, or correlation
- **THEN** the result is returned from `GET /api/v1/admin/audit` in bounded stable pagination with the global-provider scope marker and no raw token, reason, email, name, or personal-data payload

#### Scenario: Reject an unbounded audit query
- **WHEN** an audit search omits either time bound, requests a range longer than 31 days, or supplies an invalid cursor or limit
- **THEN** the request is rejected with the governed problem response and no audit rows are returned
