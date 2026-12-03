# Spec Delta

## Purpose

Defines academic years, terms, programme and curriculum versions, course offerings, assignments, and valid student registration for institution-scoped study.

## ADDED Requirements

### Requirement: Academic structures are versioned
The system SHALL represent academic years, terms, programmes, curriculum versions, courses, credits, offerings, sections, and faculty assignments with explicit effective states and institution ownership.

#### Scenario: Publish an offering
- **WHEN** an authorized operator activates a course offering for a valid curriculum and term and assigns faculty
- **THEN** the offering exposes its version, capacity, section, faculty, and institution scope for registration

#### Scenario: Reject invalid setup
- **WHEN** an operator activates an offering for an inactive curriculum or assigns faculty outside the institution scope
- **THEN** the operation is rejected without a partial academic setup

### Requirement: Course registration enforces academic validity
The system SHALL accept registration only for eligible students and valid offerings, respecting curriculum, term, capacity, duplicate, prerequisite, and institution constraints.

#### Scenario: Register a valid course
- **WHEN** an enrolled student registers for an open offering in the active term
- **THEN** one registration is created and the student schedule reflects the offering

#### Scenario: Scope student self-registration
- **WHEN** a student principal submits a registration for an institution and student identifier
- **THEN** the request is accepted only when the fresh institution scope and student identifier claim match the command

#### Scenario: Reject invalid registration
- **WHEN** the student exceeds capacity, repeats a course, violates curriculum or prerequisite rules, or targets another institution
- **THEN** the request returns a specific validation or permission problem and no registration is created

### Requirement: Academic commands are idempotent and scoped
The system SHALL require idempotency for retriable setup and registration commands and SHALL return the original result for equivalent duplicates within the same institution scope.

#### Scenario: Duplicate registration
- **WHEN** a client retries a registration with the same key and intent
- **THEN** one registration and one corresponding event exist

#### Scenario: Cross-tenant event
- **WHEN** a consumer receives a registration event whose institution does not match its local aggregate
- **THEN** it rejects or quarantines the event, emits a metric, and does not mutate local state

### Requirement: Academic activity is auditable and compatible
The system SHALL audit structural and registration decisions, expose registration and capacity metrics, propagate W3C traces, and reject incompatible REST or event changes without a new version. Events and telemetry SHALL exclude PII, secrets, SQL text, and raw exception data.

#### Scenario: Audit a capacity failure
- **WHEN** a registration is rejected because capacity is exhausted
- **THEN** the rejected decision and actor are durably searchable in audit history and the trace and metric contain institution and correlation identifiers without PII

### Requirement: Academic delivery is verified from contract through Compose
The academic workstream SHALL own versioned machine contracts, compatible service-owned migrations, authorization and audit policy, event handling, and idempotency, and SHALL verify them with unit, PostgreSQL/Kafka integration, authenticated Compose end-to-end, failure-recovery, and packaged startup tests.

#### Scenario: Verify academic setup and registration
- **WHEN** the academic workstream is accepted from a clean checkout
- **THEN** contracts and migrations validate, unit and integration suites cover valid and invalid registration decisions, and the isolated Compose journey registers one student without duplicate state

#### Scenario: Recover without weakening scope
- **WHEN** a database or Kafka dependency is unavailable, an event is duplicated or poisoned, or identity, institution scope, authority, MFA, or required reason is missing or invalid
- **THEN** mutations fail closed or retry within policy, poisoned work reaches the DLQ for authorized replay, and recovery creates no duplicate academic state
