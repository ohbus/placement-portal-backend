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
- **THEN** the consumer applies it at most once for its effect, records the replay actor and reason, and reports the outcome

### Requirement: Compatibility is enforced before release
The system SHALL validate AsyncAPI and JSON Schema compatibility for additive changes and SHALL require a new version for incompatible changes, with contract test evidence.

#### Scenario: Break a consumer contract
- **WHEN** a schema removes a required field or changes its type without versioning
- **THEN** the contract gate fails and the incompatible event is not releasable

#### Scenario: Observe propagation
- **WHEN** an event is produced and consumed successfully
- **THEN** lag, retry, DLQ, and propagation-latency metrics plus correlated traces and structured logs are available without PII
