# Spec Delta

## Purpose

Defines the authoritative admission-to-enrolment journey, including applicant verification, offers, student identity, and institution-scoped lifecycle state.

## ADDED Requirements

### Requirement: Applications follow the defined lifecycle
The system SHALL support application cycles and the states `DRAFT`, `SUBMITTED`, `UNDER_REVIEW`, `NEEDS_INFORMATION`, `WAITLISTED`, `OFFERED`, `REJECTED`, `ACCEPTED`, `ENROLLED`, and `WITHDRAWN` with validated transitions.

#### Scenario: Submit and offer an application
- **WHEN** an applicant submits complete data, staff verify it, and an authorized officer offers admission
- **THEN** each transition is recorded with actor and time and the applicant can accept the offer

#### Scenario: Reject an invalid transition
- **WHEN** a rejected application is directly marked enrolled
- **THEN** the transition is denied with a problem response and the state remains rejected

### Requirement: Enrolment creates one authoritative student
The system SHALL create exactly one institution-scoped student record when an accepted offer is enrolled and SHALL use a stable application-to-student relationship.

#### Scenario: Successful enrolment
- **WHEN** an accepted offer is enrolled
- **THEN** one student record and one student-enrolled event are created with the operating and awarding institution context

#### Scenario: Duplicate enrolment
- **WHEN** the enrolment command or event is delivered repeatedly
- **THEN** the original student identifier and result are returned and no second student is created

### Requirement: Admissions protect tenant and identity boundaries
The system SHALL validate institution, programme, cycle, document, and applicant permissions and SHALL prevent users from viewing or mutating another institution's applications or students.

#### Scenario: Cross-institution application access
- **WHEN** a college operator requests an application belonging to another college or university
- **THEN** the request is denied without record disclosure

#### Scenario: Missing information
- **WHEN** verification finds a required document or field missing
- **THEN** the application moves to `NEEDS_INFORMATION`, identifies the requested items, and cannot be offered until resolved

### Requirement: Admission propagation is reliable and observable
The system SHALL persist admission state and outbox records atomically, retry dependent events, audit lifecycle decisions, emit business metrics and traces, and publish compatible versioned contracts.

#### Scenario: Event dependency failure
- **WHEN** Kafka is unavailable after an offer or enrolment transaction commits
- **THEN** the state remains durable, publication retries, and consumers do not receive duplicate business effects after recovery

#### Scenario: Trace an enrolment
- **WHEN** enrolment completes
- **THEN** the audit record, event, metric, and trace carry application/student IDs, institution ID, actor, correlation ID, and schema version without PII payloads
