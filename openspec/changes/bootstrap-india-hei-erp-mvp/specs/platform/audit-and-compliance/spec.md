# Spec Delta

## Purpose

Defines tamper-evident operational history and durable privacy workflows so
institution activity, privileged access, retention, and data requests remain
accountable through executable self-service and administration HTTP operations.

## ADDED Requirements

### Requirement: Audit history is append-only and searchable
The system SHALL record security, authorization, lifecycle, workflow, export, document, and administrative actions in append-only audit history with actor, institution, target, outcome, reason where required, time, correlation, and integrity metadata.

The audit service SHALL own audit persistence and SHALL expose an authenticated,
bounded administrative search route for the provider BFF; no other service may
query its tables or use its database credentials.

#### Scenario: Search an audit event
- **WHEN** an authorized auditor searches by institution, actor, target, action, outcome, or bounded time range
- **THEN** matching records are returned in stable pagination order, limited to at most 100 records, and cannot be edited through the application

#### Scenario: Search through the service-owned administrative route
- **WHEN** the provider BFF requests global or institution-scoped audit evidence
- **THEN** the audit service rechecks MFA, reason, and scope, applies bounded filters, and returns safe records or a fail-closed dependency response

#### Scenario: Reject audit mutation
- **WHEN** any service attempts to update or delete a committed audit record
- **THEN** the operation is denied and an integrity failure is exposed

#### Scenario: Ingest an audit event exactly once
- **WHEN** the audit consumer receives a valid event, including a redelivered event identity
- **THEN** the first delivery appends one institution-scoped record with hashed actor/reason values and chained integrity metadata, while the redelivery is a no-op
- **AND** a reused event identity with a different payload is rejected, and bounded institution search returns the committed record without raw identity values

#### Scenario: Preserve audit integrity timestamp precision
- **WHEN** an audit event carries a timestamp with sub-microsecond precision
- **THEN** persistence, idempotency hashing, and integrity-chain verification use the same database-supported microsecond timestamp

### Requirement: Privacy and consent records are scoped
The durable privacy runtime SHALL present applicable privacy notices, store
consent and withdrawal records with purpose and time, and enforce institution
and lawful workflow scope for access through versioned self-service and
administration HTTP operations.

#### Scenario: Withdraw consent
- **WHEN** a person withdraws a revocable consent
- **THEN** the withdrawal is recorded and downstream processing that requires that consent is prevented or flagged according to policy

#### Scenario: Deny unauthorized privacy access
- **WHEN** an institution user requests another institution's consent or privacy record
- **THEN** access is denied without disclosing its existence

### Requirement: Data requests and retention are controlled
The durable privacy runtime SHALL accept authorized data-access, correction,
deletion, and retention requests over HTTP, apply configured retention rules,
and preserve legally or operationally required audit evidence.

#### Scenario: Process a data request
- **WHEN** an authorized request is submitted with a valid subject and institution scope
- **THEN** the request receives a tracked state, audit history, and bounded processing outcome

#### Scenario: Preserve required evidence
- **WHEN** a retention job reaches an audit record subject to a hold
- **THEN** the append-only audit record is not deleted and an append-only
  `audit_retention_decisions` record records `RETAIN_HELD` with the active hold
  identifier and a privacy-safe reason hash

### Requirement: Audit ingestion is reliable and observable
The system SHALL make audit ingestion idempotent, retry failed writes without loss, expose audit lag and integrity metrics, propagate traces, and version audit events compatibly without PII in telemetry.

#### Scenario: Duplicate audit event
- **WHEN** the same event is delivered twice
- **THEN** one audit record is retained and the duplicate is acknowledged without changing history

#### Scenario: Recover audit storage
- **WHEN** audit storage is temporarily unavailable
- **THEN** durable retry or quarantine preserves the event, alerts on lag, and does not silently drop the audit record

#### Scenario: Recover durable privacy HTTP state
- **WHEN** an authenticated privacy request is committed and the HTTP service restarts before the next status or approval call
- **THEN** the request remains durable, duplicate idempotency returns the original identifier, and cross-institution access remains denied after restart

### Requirement: Personal-data processing is policy-gated
The system SHALL require an active privacy policy for every personal-data workflow. The policy SHALL identify purpose, jurisdiction, lawful basis, notice version, retention class, institution, installation region, and whether consent is required; missing policy SHALL fail closed.

#### Scenario: Block an ungoverned workflow
- **WHEN** a service attempts to create or propagate personal data without an active policy
- **THEN** the operation is rejected before persistence or publication and the audit record contains only safe identifiers

### Requirement: Data-subject rights are approved and idempotent
The durable privacy runtime SHALL accept access, rectification, erasure,
restriction, portability, objection, and consent-withdrawal requests through
versioned HTTP operations for a verified subject or documented administrator
verification. Requests SHALL be institution-scoped, idempotent by operation,
scope, institution, and key, audited, and tracked through terminal status.

#### Scenario: Approve an access request
- **WHEN** a verified subject submits an access request and a platform super-admin approves it with MFA and reason
- **THEN** the owning services contribute a JSON or CSV export to one private artifact with an expiry, and the download and outcome are audited without putting payload data in telemetry

#### Scenario: Deny an unverified or cross-institution request
- **WHEN** a request cannot prove subject authority or targets another institution
- **THEN** it is denied without revealing whether the subject or records exist

#### Scenario: Apply rectification safely
- **WHEN** an approved rectification names fields permitted by the active policy
- **THEN** only those fields change, old/new values are protected from telemetry, and the audit history records field names, hashes, actor, reason, and correlation

### Requirement: Privacy approval fails closed
Privacy requests SHALL remain pending until platform super-admin approval or
rejection with MFA and a reason. Missing, stale, invalid, or ambiguous identity,
scope, policy, verification, MFA, reason, audit capability, or required
dependency SHALL fail closed.

#### Scenario: Deny an incomplete approval
- **WHEN** an approval lacks any required current authority, scope, policy, verification, MFA, reason, audit capability, or dependency
- **THEN** the request remains unchanged and no protected data or subject-existence signal is returned

### Requirement: Erasure preserves mandatory evidence
The durable privacy runtime SHALL delete eligible personal data and
irreversibly anonymize data required for academic, financial, statutory,
operational, or audit retention. It SHALL preserve minimal immutable tombstones
and SHALL refuse destructive work while a legal or operational hold is active.

#### Scenario: Erase with retained academic data
- **WHEN** an approved erasure reaches a student record with mandatory academic retention
- **THEN** optional personal fields are deleted, retained fields are irreversibly anonymized, the audit tombstone remains, and no original value is emitted

#### Scenario: Hold blocks erasure
- **WHEN** an erasure worker reaches a subject covered by an active hold
- **THEN** destructive work is skipped, the request records a blocked outcome, and the hold decision is auditable

### Requirement: Optional processing follows restriction, objection, and consent
The durable privacy runtime SHALL propagate restriction, objection, and
consent withdrawal to every downstream owner. Consent-dependent optional
processing SHALL stop at the effective time while mandatory academic,
financial, security, and audit processing continues.

#### Scenario: Withdraw consent
- **WHEN** a subject withdraws consent for a revocable purpose
- **THEN** the change is recorded once, downstream optional work is stopped or suppressed, and the response reports safe per-owner outcomes

### Requirement: Privacy operations cover governance and incidents
The durable privacy runtime SHALL expose institution-scoped administration HTTP
operations for versioned notices, processing activities, data inventories,
retention policies, consent, holds, DPIAs, transfers, breaches, approvals,
evidence, and audit history. Provider administrators SHALL remain
institution-scoped. Regulator communication SHALL remain manual/export-driven
unless an explicitly configured endpoint exists.

#### Scenario: Record a breach decision
- **WHEN** an administrator records discovery, risk, affected scope, notification deadline, decision, approval, and evidence
- **THEN** the breach register is append-only, searchable by safe identifiers, and exports the evidence package without silently calling a regulator endpoint

#### Scenario: Reject an invalid governance mutation
- **WHEN** an administrator attempts to change a notice, policy, hold, transfer, retention rule, or breach record without current MFA, a reason, an institution scope, and an available audit dependency
- **THEN** the operation fails closed without changing governance state or exposing protected data

#### Scenario: Reject a mismatched governance record scope
- **WHEN** an administrator submits a governance record whose embedded institution identifier differs from the institution-scoped command
- **THEN** the operation is rejected with no governance row or audit effect

### Requirement: Privacy HTTP status and artifacts are durable
The system SHALL expose durable status responses for every privacy request and
SHALL coordinate expiry-bound private JSON or CSV access and portability
artifacts without returning personal-data payloads in events or telemetry.

#### Scenario: Retry a privacy command
- **WHEN** a caller retries the same institution-scoped privacy command with the same idempotency key
- **THEN** the original request or outcome is returned without duplicate approval, mutation, artifact, or audit business effect

#### Scenario: Download an approved artifact
- **WHEN** a verified subject requests an unexpired artifact for an approved access or portability request
- **THEN** current authorization is rechecked, the private artifact is returned through expiry-bound access, and the download outcome is audited

#### Scenario: Fail closed for privileged status and artifact access
- **WHEN** a platform administrator without current MFA assurance, or without a matching institution scope, requests another subject's privacy status or artifact
- **THEN** the request is denied without revealing the request, artifact, or subject existence

### Requirement: Installations do not silently share data
The system SHALL default to India hosting and SHALL treat an EU installation as separately deployed. Cross-installation reads, replication, and callbacks SHALL require an explicit, approved, non-expired transfer record containing purpose, legal basis, safeguards, scope, and audit correlation.

#### Scenario: Deny an unregistered transfer
- **WHEN** an India or EU installation attempts to read or replicate personal data without an active transfer record
- **THEN** the operation is denied without disclosure and the denial is auditable
