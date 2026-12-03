# Spec Delta

## Purpose

Defines institution-scoped attendance capture and correction so teaching participation, shortage decisions, and audit history remain trustworthy.

## ADDED Requirements

### Requirement: Assigned faculty can record attendance
The system SHALL allow faculty to create sessions and mark attendance only for assigned offerings, enrolled students, valid dates, and the active academic context.

#### Scenario: Mark a session
- **WHEN** assigned faculty records attendance for an open session
- **THEN** each enrolled student receives one attendance status and the offering attendance totals update

#### Scenario: Deny unauthorized marking
- **WHEN** faculty mark an offering to which they are not assigned or a student outside the offering
- **THEN** the request is denied without changing attendance

#### Scenario: Deny inactive faculty assignment
- **WHEN** an offering's faculty assignment is inactive before session creation or marking
- **THEN** the request is denied without changing attendance

#### Scenario: Reject attendance outside the active term
- **WHEN** assigned faculty creates a session dated outside the offering's active institution-scoped term
- **THEN** the session is rejected before persistence with no attendance state change

### Requirement: Locked attendance needs approved correction
The system SHALL lock attendance according to the configured window and SHALL require an authorized correction reason and approval to change locked records.

#### Scenario: Correct a locked record
- **WHEN** an authorized approver accepts a correction with a reason
- **THEN** the prior value remains in history, the corrected value is versioned, and the shortage calculation is recomputed

#### Scenario: Reject unapproved correction
- **WHEN** a user edits a locked record without correction authority or reason
- **THEN** the request is rejected and the original record is unchanged

#### Scenario: Require a locked session before correction
- **WHEN** an authorized correction command targets a mark in an open attendance session
- **THEN** the request is rejected before mutation; after the session is locked, the reasoned correction versions the mark and recomputes shortage

### Requirement: Attendance supports idempotency and recovery
The system SHALL make session creation, marking, and correction commands idempotent and SHALL retry downstream shortage or KPI propagation without duplicating attendance state.

#### Scenario: Duplicate marking
- **WHEN** the same marking request is retried with the same idempotency key
- **THEN** one attendance result is stored and the original response is returned

#### Scenario: Dependency recovery
- **WHEN** KPI or notification publication fails after attendance commits
- **THEN** the attendance remains durable, publication retries, and recovery does not duplicate shortage reports

#### Scenario: Reject inbox event identity reuse
- **WHEN** an inbox event is redelivered with an existing event ID but a different institution, event type, or payload
- **THEN** processing fails closed with an inbox conflict, the existing delivery record remains unchanged, and no notification side effect is invoked

### Requirement: Shortages and activity are observable
The system SHALL calculate configured attendance thresholds, expose shortage reporting only within scope, audit changes and exports, emit metrics and traces, and publish compatible event contracts. Events and telemetry SHALL exclude PII, secrets, SQL text, and raw exception data.

#### Scenario: Report a shortage
- **WHEN** a student's attendance falls below the configured threshold
- **THEN** the authorized report includes the shortage status and audit, metric, and trace records identify the institution and correlation without PII

#### Scenario: Apply a bounded attendance window
- **WHEN** an authorized operator requests a shortage report with a valid minimum percentage and rolling window
- **THEN** only sessions inside that window contribute to the total, attended, absent, and shortage values; the legacy report remains an unbounded historical view

The bounded report is exposed at `GET /api/v1/academics/attendance/shortages/{studentId}/report` and requires
`X-Institution-Id`, `X-Access-Reason`, `minimum_percentage`, and `window_days`; invalid or missing policy values fail closed.

### Requirement: Attendance delivery is verified from contract through Compose
The attendance workstream SHALL own versioned machine contracts, compatible service-owned migrations, authorization and audit policy, event handling, and idempotency, and SHALL verify them with unit, PostgreSQL/Kafka integration, authenticated Compose end-to-end, failure-recovery, and packaged startup tests.

#### Scenario: Verify attendance and correction
- **WHEN** the attendance workstream is accepted from a clean checkout
- **THEN** contracts and migrations validate, unit and integration suites cover marking, locking, correction, and shortage decisions, and the isolated Compose journey preserves versioned history

#### Scenario: Recover attendance safely
- **WHEN** a database or Kafka dependency is unavailable, an event is duplicated or poisoned, or identity, institution scope, faculty assignment, MFA, or required correction reason is missing or invalid
- **THEN** mutations fail closed or retry within policy, poisoned work reaches the DLQ for authorized replay, and recovery does not duplicate sessions, marks, corrections, or shortages
