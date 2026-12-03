# Spec Delta

## Purpose

Defines the authoritative admission-to-enrolment journey, including applicant verification, offers, student identity, and institution-scoped lifecycle state.

## ADDED Requirements

### Requirement: Applications follow the defined lifecycle
The system SHALL support application cycles and the application states `DRAFT`, `SUBMITTED`, `UNDER_REVIEW`, `NEEDS_INFORMATION`, `WAITLISTED`, `OFFERED`, `REJECTED`, `ACCEPTED`, and `WITHDRAWN` with validated transitions. Task 4.1 owns this application lifecycle through acceptance or withdrawal and SHALL NOT create a student or apply the enrolment outcome.

#### Scenario: Submit and offer an application
- **WHEN** an applicant submits complete data, staff verify it, and an authorized officer offers admission
- **THEN** each transition is recorded with actor and time and the applicant can accept the offer

#### Scenario: Reject an invalid transition
- **WHEN** a rejected application is directly marked enrolled
- **THEN** the transition is denied with a problem response and the state remains rejected

#### Scenario: Keep enrolment outside the application lifecycle unit
- **WHEN** an application reaches `ACCEPTED`
- **THEN** task 4.1 has completed its owned business effect without creating a student, linking a student, publishing `student.enrolled`, or recording an enrolment outcome

### Requirement: Enrolment creates one authoritative student
Task 4.2 SHALL own enrolment, student creation, the stable application-to-student relationship, the enrolment outcome, and publication of `student.enrolled`. The system SHALL create exactly one institution-scoped student record when an accepted offer is enrolled.

#### Scenario: Successful enrolment
- **WHEN** an accepted offer is enrolled
- **THEN** one student record, one stable application-to-student linkage, one enrolment outcome, and one `student.enrolled` event are created with the operating and awarding institution context

#### Scenario: Duplicate enrolment
- **WHEN** the enrolment command or event is delivered repeatedly
- **THEN** the original student identifier and result are returned and no second student is created

#### Scenario: Retry enrolment after application state changes
- **WHEN** an accepted application is enrolled successfully, then its lifecycle state changes before the same idempotency key is retried
- **THEN** the persisted enrolment result is returned before re-evaluating the current application state and no duplicate student, linkage, outcome, or event is created

### Requirement: Admissions HTTP and event contracts are executable and typed
The checked-in OpenAPI SHALL advertise the admissions application and enrolment commands as executable operations owned by `admissions-student-service`. Requests and successful responses SHALL use named, typed schemas rather than free-form objects. AsyncAPI SHALL bind `student.application.submitted` and `student.enrolled` to versioned typed payload schemas containing only required non-PII data.

#### Scenario: Validate an application command contract
- **WHEN** the executable OpenAPI and its admissions request and response examples are checked
- **THEN** every required field, identifier, lifecycle action, success response, problem response, institution scope, and `Idempotency-Key` rule validates against a named schema

#### Scenario: Validate the submitted application event
- **WHEN** `student.application.submitted` is published
- **THEN** its CloudEvent envelope and typed event data validate against their registered schemas and contain no applicant name, contact detail, document contents, or other direct PII

### Requirement: Admissions protect tenant and identity boundaries
The system SHALL validate institution, programme, cycle, document, and applicant permissions and SHALL prevent users from viewing or mutating another institution's applications or students.

#### Scenario: Cross-institution application access
- **WHEN** a college operator requests an application belonging to another college or university
- **THEN** the request is denied without record disclosure

#### Scenario: Missing information
- **WHEN** verification finds a required document or field missing
- **THEN** the application moves to `NEEDS_INFORMATION`, identifies the requested items, and cannot be offered until resolved

#### Scenario: Missing security context
- **WHEN** an admissions command has missing, stale, invalid, or ambiguous identity, institution scope, authority, or required MFA or reason context
- **THEN** it fails closed without reading or mutating an application, enrolment, linkage, or student record

### Requirement: Admission propagation is reliable and observable
The system SHALL persist admission state and outbox records atomically, retry dependent events with bounded backoff, audit lifecycle decisions, emit privacy-safe business metrics and traces, and publish compatible versioned contracts. Retriable commands SHALL namespace idempotency by operation, resolved scope, institution identifier, and caller-supplied key so that independent institutions may safely reuse the same key; admissions commands SHALL never use global scope.

#### Scenario: Event dependency failure
- **WHEN** Kafka is unavailable after an offer or enrolment transaction commits
- **THEN** the state remains durable, publication retries, and consumers do not receive duplicate business effects after recovery

#### Scenario: Independent institutions reuse an idempotency key
- **WHEN** equivalent admissions commands for two different institutions use the same caller-supplied idempotency key
- **THEN** each institution receives its own scoped result and neither command replays or conflicts with the other institution's record

#### Scenario: Trace an enrolment
- **WHEN** enrolment completes
- **THEN** the audit record contains the governed application, student, institution, and actor identifiers; the event contains only its contract-required safe identifiers and schema version; traces and logs contain permitted correlation context; and metrics use only bounded non-PII labels

#### Scenario: Preserve enrolment trace context
- **WHEN** an enrolment request carries a valid correlation UUID and W3C `traceparent`
- **THEN** the validated context is persisted with the enrolment audit/outbox records and malformed context is rejected before mutation

#### Scenario: Preserve database timestamp precision
- **WHEN** an application or enrolment result is persisted and then read back from PostgreSQL
- **THEN** its domain timestamps retain the database-supported microsecond precision so an idempotent retry and a scoped read return the same result
