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

### Requirement: Locked attendance needs approved correction
The system SHALL lock attendance according to the configured window and SHALL require an authorized correction reason and approval to change locked records.

#### Scenario: Correct a locked record
- **WHEN** an authorized approver accepts a correction with a reason
- **THEN** the prior value remains in history, the corrected value is versioned, and the shortage calculation is recomputed

#### Scenario: Reject unapproved correction
- **WHEN** a user edits a locked record without correction authority or reason
- **THEN** the request is rejected and the original record is unchanged

### Requirement: Attendance supports idempotency and recovery
The system SHALL make session creation, marking, and correction commands idempotent and SHALL retry downstream shortage or KPI propagation without duplicating attendance state.

#### Scenario: Duplicate marking
- **WHEN** the same marking request is retried with the same idempotency key
- **THEN** one attendance result is stored and the original response is returned

#### Scenario: Dependency recovery
- **WHEN** KPI or notification publication fails after attendance commits
- **THEN** the attendance remains durable, publication retries, and recovery does not duplicate shortage reports

### Requirement: Shortages and activity are observable
The system SHALL calculate configured attendance thresholds, expose shortage reporting only within scope, audit changes and exports, emit metrics and traces, and publish compatible event contracts.

#### Scenario: Report a shortage
- **WHEN** a student's attendance falls below the configured threshold
- **THEN** the authorized report includes the shortage status and audit, metric, and trace records identify the institution and correlation without PII
