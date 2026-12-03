# Spec Delta

## Purpose

Defines the provider administration surface for institution topology, identity metadata, operational health, audit, and KPI visibility without owning academic truth.

## ADDED Requirements

### Requirement: The executable control plane exposes implemented provider operations
The executable control plane SHALL provide authorized BFF APIs for institution
topology, IdP configuration metadata, service health, Kafka and DLQ status,
authorized DLQ replay, audit search, KPI views, and dashboard links, together
with a provider-only Angular SPA.

#### Scenario: Discover provider operations
- **WHEN** a client inspects the executable OpenAPI contract
- **THEN** it finds the implemented topology, IdP metadata, health, broker/DLQ, authorized replay, audit, KPI, and dashboard-link routes with explicit BFF ownership

### Requirement: Executable contracts identify only implemented ownership
The executable OpenAPI SHALL contain only routes backed by the local runtime.
Implemented BFF operations SHALL have explicit gateway or service ownership,
and topology commands and emitted topology events SHALL retain explicit
platform-access ownership entries.

#### Scenario: Reconcile executable routes and ownership maps
- **WHEN** the contract and ownership maps are checked together
- **THEN** institution, campus, department, and relationship topology commands and events are mapped to platform-access-service, authorized replay names its service-local owner, and each executable provider BFF route names its runtime owner

#### Scenario: Reject academic mutation
- **WHEN** a control-plane user attempts to edit marks or attendance through the provider UI
- **THEN** the system exposes no such mutation and the API rejects the unsupported operation

### Requirement: Admin access is globally privileged but controlled
The system SHALL require the provider super-admin role and MFA for global
administration, require a reason for cross-tenant reads, exports, and mutations,
and display the active institution or global scope on every control-plane view.

#### Scenario: Tenant isolation in the UI
- **WHEN** an institution operator signs in
- **THEN** the control plane shows only permitted institution and organization data and hides global controls

#### Scenario: Missing reason
- **WHEN** a super-admin attempts a cross-tenant read or mutation without a reason
- **THEN** the operation is denied and no data is returned or changed

### Requirement: The packaged SPA serves safely
The system SHALL build the Angular provider SPA from the generated OpenAPI
client, package it in the admin application OCI image, and serve it with index
fallback only for non-API, non-health, non-metrics, and non-static-asset paths,
while preserving API and asset error semantics.

#### Scenario: Deep link
- **WHEN** an authorized user loads a control-plane route directly
- **THEN** the SPA entry point is returned without intercepting `/api`, `/health`, `/metrics`, or a missing asset

#### Scenario: Duplicate admin command
- **WHEN** the admin UI retries a topology command with the same idempotency key
- **THEN** the original result is shown once and the audit trail contains one mutation

#### Scenario: Package and load the control plane
- **WHEN** the production admin artifact is built and started from a clean checkout using Docker only
- **THEN** authenticated API calls, static assets, and direct SPA deep links work without a host-installed JVM or Node runtime

### Requirement: The provider workspace is accessible and provider-only
The Angular Material workspace SHALL expose only provider administration
screens, use the generated OpenAPI client, show active scope and MFA-sensitive
controls, and pass automated accessibility checks.

#### Scenario: Exclude academic workspaces
- **WHEN** a provider user navigates the control plane
- **THEN** no applicant, student, faculty, marks, attendance, or academic mutation screen is present

#### Scenario: Use an MFA-sensitive control
- **WHEN** current MFA assurance is absent or stale for a privileged action
- **THEN** the control is unavailable and the BFF independently denies any direct request without changing state

### Requirement: Replay command acknowledgements survive instance changes
The BFF SHALL persist replay command acknowledgements in a private database,
keyed by replay operation, explicit global or institution scope, and idempotency
key. It SHALL bind the acknowledgement to the authenticated issuer and subject
and the DLQ record identifier. Every retry SHALL recheck authorization.

#### Scenario: Retry on another instance
- **WHEN** an authorized caller retries a replay command with the same scope, key, and DLQ record after restart or on another BFF instance
- **THEN** it receives the stored command and correlation identifiers with the duplicate status
- **AND** a different actor or DLQ record using that key within the same scope receives a conflict without those identifiers
- **AND** the same key can be used independently in another institution or global scope

#### Scenario: Replay acknowledgement storage is unavailable
- **WHEN** the BFF cannot read or write the replay acknowledgement store
- **THEN** it returns a dependency problem and exposes no successful acknowledgement

#### Scenario: Preserve replay audit context
- **WHEN** the BFF accepts a replay command with an access reason and valid W3C
  trace context
- **THEN** the durable acknowledgement records the authenticated actor, explicit
  scope, reason, correlation ID, and trace context alongside the idempotency key
- **AND** an invalid trace context is rejected before the acknowledgement store
  is changed

### Requirement: Admin operations are observable and contract-checked
The system SHALL generate the admin client from the checked-in REST contract and
SHALL emit audit events, metrics, and traces for searches, exports, mutations,
health views, and failed dependency calls. Export operations SHALL use the
versioned private export-artifact contract.

#### Scenario: Contract or dependency failure
- **WHEN** a generated client is incompatible or Kafka health cannot be read
- **THEN** CI rejects incompatible contracts or the UI shows a correlated dependency error without exposing secrets, and the event/schema version remains explicit

#### Scenario: Report the configured JWT issuer
- **WHEN** an authorized provider requests IdP metadata with a valid public HTTP(S) issuer configured for JWT verification
- **THEN** the admin BFF reports that issuer with status `CONFIGURED`

#### Scenario: Reject incomplete IdP metadata
- **WHEN** the configured JWT issuer is absent, unresolved, not an HTTP(S) URL, or contains user information, a query, or a fragment
- **THEN** the admin BFF returns bounded `UNKNOWN`/`UNAVAILABLE` metadata and never exposes a configuration placeholder or raw dependency value

#### Scenario: Normalize Kafka control status
- **WHEN** the provider requests Kafka/DLQ status with an absent, invalid, or unavailable dependency response
- **THEN** the BFF returns a bounded degraded status without exposing raw dependency data, and valid broker status remains explicitly distinguishable from DLQ availability

### Requirement: Global access evidence is searchable and schema-compatible
The system SHALL expose `GET /api/v1/admin/audit` for provider-global audit search with required bounded time range, stable cursor pagination, and a maximum page size of 100.

The BFF SHALL obtain audit records through the authenticated audit-service
search contract; it SHALL never read the audit-service database directly.

#### Scenario: Search within bounded pagination
- **WHEN** a provider-global audit search supplies valid time bounds and cursor pagination
- **THEN** the system returns results from `GET /api/v1/admin/audit` with a page size no greater than 100

#### Scenario: Keep audit storage service-owned
- **WHEN** the BFF serves a provider audit search
- **THEN** it forwards the caller's bearer, reason, correlation, scope, and bounded filters to the audit-service admin search route and returns a dependency error when that service or its storage is unavailable

#### Scenario: Fail closed for bounded institution audit search
- **WHEN** an authenticated institution operator submits bounded audit filters and the audit-service dependency is unavailable
- **THEN** the BFF returns `503 Service Unavailable` without returning audit rows or a successful acknowledgement

### Requirement: Generated audit queries retain bounded filters
The provider client SHALL generate typed audit query fields for scope,
institution, action, actor, outcome, correlation, and cursor while preserving
the required time window and page-size bounds.

#### Scenario: Preserve audit filters in the generated client
- **WHEN** a provider operator supplies bounded audit filters
- **THEN** the generated client forwards them to the BFF without adding an unbounded page or business mutation route

### Requirement: Global audit search is safely scoped
Audit search SHALL cover implemented provider administration reads, mutations,
and denials, including privacy export creation and access, and SHALL support
filtering by actor issuer and subject, action, outcome, institution scope,
request correlation, and W3C trace context.

#### Scenario: Filter global evidence
- **WHEN** a provider super-admin searches global audit evidence by actor, action, outcome, institution scope, correlation, or W3C trace context
- **THEN** matching implemented provider administration reads, mutations, privacy export creation or access, and denials are searchable

### Requirement: Audit responses are safe and explicitly scoped
Global records SHALL carry `GLOBAL_PROVIDER`; institution records SHALL carry `INSTITUTION`. Audit responses SHALL expose only safe identifiers and operational metadata.

The audit-service admin search route SHALL enforce the same provider MFA,
institution scope, and access-reason policy as the BFF and SHALL return only
records owned by the requested scope.

#### Scenario: Exclude sensitive audit fields
- **WHEN** audit evidence is returned
- **THEN** raw tokens, reasons, email addresses, names, and other personal-data payloads are excluded

#### Scenario: Audit topology reads and denials
- **WHEN** a topology list succeeds or a scoped topology request is denied
- **THEN** the corresponding success or denial is append-only audit evidence with correlation, trace context, actor issuer/subject, and an explicit institution scope

#### Scenario: Preserve unknown legacy scope
- **WHEN** a pre-search audit row has no reliable scope classification
- **THEN** migration does not classify it as `GLOBAL_PROVIDER`, and search excludes it until it is explicitly classified

### Requirement: The control plane exposes durable privacy administration
The executable control plane SHALL expose versioned privacy administration
operations, including verification review, approval or rejection, access and
portability exports, rectification, restriction, erasure or anonymization,
consent, holds, retention, transfers, breaches, and request status. These
operations SHALL use the versioned privacy schemas, including
`contracts/privacy/v1/export-artifact.schema.json`.

#### Scenario: Authorize a privacy export
- **WHEN** a provider super-admin with current MFA and a reason invokes `POST /api/v1/admin/privacy/requests/{requestId}/export` for an approved request in scope
- **THEN** one idempotent private expiry-bound export artifact is coordinated and the action is audited without returning its payload in telemetry

#### Scenario: Fail closed on missing privacy evidence
- **WHEN** identity, scope, verification, approval, MFA, reason, active policy, audit capability, or a required dependency is missing, stale, invalid, ambiguous, or unavailable
- **THEN** the privacy operation is denied without state change or subject-existence disclosure

#### Scenario: Search a global operation
- **WHEN** a provider super-admin with MFA searches for a cross-tenant operation by actor, action, outcome, or correlation
- **THEN** the result is returned from `GET /api/v1/admin/audit` in bounded stable pagination with the global-provider scope marker and no raw token, reason, email, name, or personal-data payload

#### Scenario: Reject an unbounded audit query
- **WHEN** an audit search omits either time bound, requests a range longer than 31 days, or supplies an invalid cursor or limit
- **THEN** the request is rejected with the governed problem response and no audit rows are returned
