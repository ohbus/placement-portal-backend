# Spec Delta

## Purpose

Defines tamper-evident operational history and the future durable privacy
workflows so institution activity, privileged access, retention, and data
requests remain accountable. The current executable slice exposes audit
search/topology behavior and a dependency-free privacy policy self-check; it
does not expose public privacy HTTP operations.

## ADDED Requirements

### Requirement: Audit history is append-only and searchable
The system SHALL record security, authorization, lifecycle, workflow, export, document, and administrative actions in append-only audit history with actor, institution, target, outcome, reason where required, time, correlation, and integrity metadata.

#### Scenario: Search an audit event
- **WHEN** an authorized auditor searches by institution, actor, target, time, or outcome
- **THEN** matching records are returned in stable pagination order and cannot be edited through the application

#### Scenario: Reject audit mutation
- **WHEN** any service attempts to update or delete a committed audit record
- **THEN** the operation is denied and an integrity failure is exposed

### Requirement: Privacy and consent records are scoped
The privacy policy core and future durable runtime SHALL present applicable
privacy notices, store consent and withdrawal records with purpose and time, and
enforce institution and lawful workflow scope for access. The current
executable slice SHALL keep these operations in the self-check/contract-only
boundary until durable HTTP ownership exists.

#### Scenario: Withdraw consent
- **WHEN** a person withdraws a revocable consent
- **THEN** the withdrawal is recorded and downstream processing that requires that consent is prevented or flagged according to policy

#### Scenario: Deny unauthorized privacy access
- **WHEN** an institution user requests another institution's consent or privacy record
- **THEN** access is denied without disclosing its existence

### Requirement: Data requests and retention are controlled
The future durable privacy runtime SHALL accept authorized data-access,
correction, and deletion or retention requests, apply configured retention
rules, and preserve legally or operationally required audit evidence. The
current slice SHALL not advertise or expose these request operations over HTTP.

#### Scenario: Process a data request
- **WHEN** an authorized request is submitted with a valid subject and institution scope
- **THEN** the request receives a tracked state, audit history, and bounded processing outcome

#### Scenario: Preserve required evidence
- **WHEN** a retention job reaches an audit record subject to a hold
- **THEN** the record is retained and the hold decision is auditable

### Requirement: Audit ingestion is reliable and observable
The system SHALL make audit ingestion idempotent, retry failed writes without loss, expose audit lag and integrity metrics, propagate traces, and version audit events compatibly without PII in telemetry.

#### Scenario: Duplicate audit event
- **WHEN** the same event is delivered twice
- **THEN** one audit record is retained and the duplicate is acknowledged without changing history

#### Scenario: Recover audit storage
- **WHEN** audit storage is temporarily unavailable
- **THEN** durable retry or quarantine preserves the event, alerts on lag, and does not silently drop the audit record

### Requirement: Personal-data processing is policy-gated
The system SHALL require an active privacy policy for every personal-data workflow. The policy SHALL identify purpose, jurisdiction, lawful basis, notice version, retention class, institution, installation region, and whether consent is required; missing policy SHALL fail closed.

#### Scenario: Block an ungoverned workflow
- **WHEN** a service attempts to create or propagate personal data without an active policy
- **THEN** the operation is rejected before persistence or publication and the audit record contains only safe identifiers

### Requirement: Data-subject rights are approved and idempotent
The future durable privacy runtime SHALL accept access, rectification,
erasure, restriction, portability, objection, and consent-withdrawal requests
through a verified subject or documented administrator verification. Requests
SHALL be institution-scoped, idempotent, tracked, and pending until platform
super-admin approval with MFA and a reason. The current slice SHALL retain only
the versioned contracts and dependency-free self-check behavior.

#### Scenario: Approve an access request
- **WHEN** a verified subject submits an access request and a platform super-admin approves it with MFA and reason
- **THEN** the owning services contribute a JSON or CSV export to one private artifact with an expiry, and the download and outcome are audited without putting payload data in telemetry

#### Scenario: Deny an unverified or cross-institution request
- **WHEN** a request cannot prove subject authority or targets another institution
- **THEN** it is denied without revealing whether the subject or records exist

#### Scenario: Apply rectification safely
- **WHEN** an approved rectification names fields permitted by the active policy
- **THEN** only those fields change, old/new values are protected from telemetry, and the audit history records field names, hashes, actor, reason, and correlation

### Requirement: Erasure preserves mandatory evidence
The future durable privacy runtime SHALL delete eligible personal data and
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
The future durable privacy runtime SHALL propagate restriction, objection, and
consent withdrawal to every downstream owner. Consent-dependent optional
processing SHALL stop at the effective time while mandatory academic,
financial, security, and audit processing continues.

#### Scenario: Withdraw consent
- **WHEN** a subject withdraws consent for a revocable purpose
- **THEN** the change is recorded once, downstream optional work is stopped or suppressed, and the response reports safe per-owner outcomes

### Requirement: Privacy operations cover governance and incidents
The future durable privacy runtime SHALL retain versioned notices, processing
activities, data inventories, retention policies, consent records, legal holds,
DPIAs, subprocessors/transfers, breach records, notification decisions,
approvals, evidence, and audit history. Regulator communication SHALL remain
manual/export-driven unless an explicitly configured endpoint exists. The
current slice provides only the contract and self-check boundary for these
operations.

#### Scenario: Record a breach decision
- **WHEN** an administrator records discovery, risk, affected scope, notification deadline, decision, approval, and evidence
- **THEN** the breach register is append-only, searchable by safe identifiers, and exports the evidence package without silently calling a regulator endpoint

### Requirement: Installations do not silently share data
The system SHALL default to India hosting and SHALL treat an EU installation as separately deployed. Cross-installation reads, replication, and callbacks SHALL require an explicit, approved, non-expired transfer record containing purpose, legal basis, safeguards, scope, and audit correlation.

#### Scenario: Deny an unregistered transfer
- **WHEN** an India or EU installation attempts to read or replicate personal data without an active transfer record
- **THEN** the operation is denied without disclosure and the denial is auditable
