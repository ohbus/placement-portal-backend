# Spec Delta

## Purpose

Defines the reliable, compatible event contract used for state propagation, audit, notifications, analytics, and integration workflows across the ERP services.

## ADDED Requirements

### Requirement: Events use a minimal versioned envelope
The system SHALL publish CloudEvents structured JSON over Kafka with event ID, type, source service, schema version, time, aggregate ID, institution ID, actor ID, correlation ID, and causation ID, excluding PII and document contents.

#### Scenario: Publish a domain event
- **WHEN** a committed business mutation is propagated
- **THEN** its event contains the required metadata, minimal identifiers, and a registered schema version

#### Scenario: Reject malformed event
- **WHEN** a consumer receives an event missing required metadata or with an unknown schema
- **THEN** it rejects or quarantines the event without applying business state

### Requirement: Domain event data is typed
AsyncAPI SHALL bind each executable domain event to a versioned JSON Schema for its event data rather than only the generic envelope. In particular, `student.application.submitted` SHALL use a typed application-submitted schema and `student.enrolled` SHALL use a typed student-enrolled schema; both SHALL contain stable identifiers and required scope while excluding direct PII and document bytes.

#### Scenario: Validate application submission data
- **WHEN** an application submission event is linted or consumed
- **THEN** both its CloudEvent envelope and its `student.application.submitted` data validate against registered schemas before any consumer state is changed

#### Scenario: Reject generic admissions event data
- **WHEN** an executable admissions message points only to a generic event-envelope schema without its domain data schema
- **THEN** the AsyncAPI and contract gate fail before the corresponding implementation task can be completed

### Requirement: Producers and consumers are at-least-once safe
The system SHALL write business state and outbox rows atomically, process each consumer event through an inbox deduplication record, and acknowledge offsets only after local work succeeds.

#### Scenario: Duplicate delivery
- **WHEN** a consumer receives an already processed event
- **THEN** it returns success without duplicating local state or side effects

#### Scenario: Transaction failure
- **WHEN** local processing fails before commit
- **THEN** the offset is not acknowledged and the event is retried without losing the business operation

### Requirement: Failures have bounded recovery paths
The system SHALL use bounded retries, explicit dead-letter queues, operator-visible failure metadata, partition ordering by aggregate ID where required, and controlled replay that preserves idempotency.

#### Scenario: Poisoned message
- **WHEN** an event fails after the retry limit
- **THEN** it moves to the correct DLQ with failure context and stops blocking unrelated partitions

#### Scenario: Quarantine a terminal event with missing context
- **WHEN** a terminal outbox failure has no valid correlation ID
- **THEN** durable dead-letter or quarantine metadata preserves the event payload, failure identity, attempt state, available trace context, and an explicit missing-context reason
- **AND** the original event is not acknowledged as published until the durable record exists and any DLQ publication receives broker acknowledgement

#### Scenario: Replay a corrected event
- **WHEN** an authorized operator replays a DLQ event after remediation
- **THEN** the capability applies only to a valid terminal inbox projection
  record whose retained payload has already passed full envelope and schema
  validation; raw malformed authorization quarantine records are never parsed or
  replayed
- **AND** after producer or schema correction, the producer emits a new,
  complete valid versioned event through normal Kafka ingress rather than
  reusing the raw quarantine payload
- **AND** the consumer performs a bounded compare-and-set transition from an
  eligible terminal state to replay-processing, so concurrent replays have one
  winner
- **AND** it applies the event at most once for its effect, records the replay
  actor and reason, and reports the outcome
- **AND** replay authorization, state transition, projection effect, and
  replay audit metadata commit atomically or all roll back
- **AND** an associated authorization quarantine status may become `REPLAYED`
  only as bookkeeping for that valid projection replay and never makes its raw
  payload replayable
- **AND** the versioned provider replay HTTP route requires an authorized
  operator, current MFA, explicit scope and reason, an idempotency key, atomic
  audit evidence, and available authorization and audit dependencies before
  starting the governed replay transition

### Requirement: Due authorization retries are consumed
For authorization projections, a durable retry state SHALL be consumed by a
scheduled worker. The worker SHALL claim only rows whose `next_retry_at` is due,
use bounded batches and non-blocking row locks, and reuse the transactional
projection path used by broker delivery.

#### Scenario: Consume a due authorization retry
- **WHEN** an authorization projection row is retry-pending and its
  `next_retry_at` is due
- **THEN** a scheduled worker claims it with a bounded, non-blocking batch,
  retries the same idempotent projection transaction, and acknowledges or
  advances the row only after the transaction outcome is durable
- **AND** a row whose retry time is in the future is not claimed

### Requirement: Malformed authorization events are quarantined
Malformed authorization events SHALL be quarantined before any projection
write. Quarantine SHALL preserve the exact raw payload as text, a SHA-256
digest of its UTF-8 bytes, stable error identity, delivery metadata, and
available correlation/trace metadata. The raw quarantine record SHALL remain
quarantine-only and SHALL NOT be parsed, deserialized, validated for replay, or
replayed.

#### Scenario: Quarantine a malformed authorization event
- **WHEN** an authorization event is invalid JSON, has an invalid envelope, or
  has a missing event ID
- **THEN** the consumer stores the exact raw UTF-8 payload and its SHA-256
  digest with stable error identity and safe delivery metadata before
  acknowledging the offset
- **AND** no authorization projection write is applied
- **AND** after producer or schema correction, the producer emits a new,
  complete valid versioned event through normal Kafka ingress

### Requirement: Compatibility is enforced before release
The system SHALL validate AsyncAPI and JSON Schema compatibility for additive changes and SHALL require a new version for incompatible changes, with contract test evidence.

#### Scenario: Break a consumer contract
- **WHEN** a schema removes a required field or changes its type without versioning
- **THEN** the contract gate fails and the incompatible event is not releasable

#### Scenario: Observe propagation
- **WHEN** an event is produced and consumed successfully
- **THEN** lag, retry, DLQ, and propagation-latency metrics plus correlated traces and structured logs are available without PII
