# Spec Delta

## Purpose

Defines controlled assessment through immutable publication and authorized transcript delivery, including weighted grading and academic performance calculations.

## ADDED Requirements

### Requirement: Assessments and marks follow approval workflow
The system SHALL support component-weighted assessment schemes, examinations, marks entry, review, moderation, approval, and publication as distinct validated states.

#### Scenario: Approve and publish results
- **WHEN** valid marks pass review and an authorized authority approves them
- **THEN** the system calculates grades and SGPA/CGPA, publishes the result, and exposes the publication version

#### Scenario: Block premature publication
- **WHEN** a user attempts to publish marks that are incomplete, unreviewed, or unapproved
- **THEN** publication is rejected and no published result is visible

### Requirement: Published results are immutable by version
The system SHALL preserve published results and SHALL require an audited correction version with authority, reason, and approval for any post-publication change.

#### Scenario: Correct a published mark
- **WHEN** an authorized correction is approved
- **THEN** the prior publication remains retrievable, the new version supersedes it, and dependent calculations and transcripts identify the correction

#### Scenario: Reject unauthorized correction
- **WHEN** a user edits a published result without correction authority or reason
- **THEN** the operation is denied and the published result is unchanged

#### Scenario: Reject direct publication mutation
- **WHEN** a persistence client attempts to update or delete a published result version outside the correction workflow
- **THEN** the append-only guard rejects the mutation and the prior publication remains retrievable

#### Scenario: Enforce staged mark authority
- **WHEN** a mark advances through review, moderation, and approval
- **THEN** each transition requires its corresponding institution-scoped role and reason, while an unauthorized stage transition is rejected before mutation

### Requirement: Results and transcripts are institution-scoped
The system SHALL calculate grades, SGPA, and CGPA using the published curriculum and grading rules and SHALL prevent access to another institution's assessment or transcript.

#### Scenario: Generate a transcript
- **WHEN** an authorized operator requests a transcript for a published student record
- **THEN** one generated document reference is stored privately and the response provides only an authorized expiring download path

#### Scenario: Deny cross-institution transcript access
- **WHEN** a user requests a transcript outside permitted scope
- **THEN** the system denies the request without revealing document existence

### Requirement: Assessment processing is reliable and observable
The system SHALL make marks, approval, publication, correction, and transcript commands idempotent, retry document generation safely, audit access and exports, emit completion metrics and traces, and preserve compatible REST/event schemas. Events and telemetry SHALL exclude PII, document bytes, secrets, SQL text, and raw exception data.

#### Scenario: Retry transcript generation
- **WHEN** document generation fails after result publication and the command is retried
- **THEN** the published result remains unchanged and at most one equivalent transcript document is retained after recovery

#### Scenario: Preserve request trace context
- **WHEN** publication, correction, or transcript generation includes a valid correlation ID and W3C traceparent
- **THEN** the assessment event carries that context while retaining only the private document reference and never document bytes
- **AND** the transactionally paired assessment audit record retains the same correlation ID and traceparent for marks-to-publication-to-transcript traceability
- **AND WHEN** either context value is missing or malformed
- **THEN** the command is rejected before any assessment or transcript mutation

### Requirement: Assessment delivery is verified from contract through Compose
The assessment workstream SHALL own versioned machine contracts, compatible service-owned migrations, authorization and audit policy, event handling, and idempotency, and SHALL verify them with unit, PostgreSQL/Kafka integration, authenticated Compose end-to-end, failure-recovery, and packaged startup tests.

#### Scenario: Verify publication and transcript generation
- **WHEN** the assessment workstream is accepted from a clean checkout
- **THEN** contracts and migrations validate, unit and integration suites cover every publication gate and correction authority, and the isolated Compose journey produces one immutable result version and one private transcript reference

#### Scenario: Recover assessment safely
- **WHEN** a database, Kafka, or object-storage dependency is unavailable, an event is duplicated or poisoned, or identity, institution scope, publication authority, MFA, or required correction reason is missing or invalid
- **THEN** mutations fail closed or retry within policy, poisoned work reaches the DLQ for authorized replay, and recovery preserves prior publications without duplicate results or transcript documents

#### Scenario: Quarantine poisoned assessment outbox events
- **WHEN** an assessment outbox event fails broker delivery repeatedly
- **THEN** delivery retries use bounded backoff, the event is moved to the assessment DLQ after the configured attempt limit, and the published result or transcript remains unchanged.
