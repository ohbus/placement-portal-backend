# Spec Delta

## Purpose

Defines auditable institution-scoped notice creation, recipient resolution, local delivery adapters, retries, and final delivery reporting.

## ADDED Requirements

### Requirement: Notices resolve authorized audiences
The system SHALL create versioned notices with institution scope, templates, audience rules, content metadata, and a recipient set resolved from authorized academic and lifecycle data.

#### Scenario: Publish a notice
- **WHEN** an authorized operator publishes a notice to a valid institution audience
- **THEN** the resolved recipient identifiers and delivery status are recorded without placing PII in events

#### Scenario: Reject unsafe audience
- **WHEN** a notice targets an unresolved or cross-institution audience
- **THEN** publication is rejected with no deliveries scheduled

### Requirement: Local delivery adapters are deterministic
The system SHALL deliver email through the local SMTP/Mailpit adapter and SMS through an auditable local adapter, with pending, sent, failed, and suppressed statuses.

#### Scenario: Deliver email
- **WHEN** a valid notice has a resolvable email recipient
- **THEN** Mailpit receives the message and the delivery record contains its status and correlation identifiers

#### Scenario: Adapter failure
- **WHEN** the SMTP or SMS adapter fails
- **THEN** the delivery is marked retryable or failed according to policy and the notice remains auditable

### Requirement: Delivery retries are idempotent
The system SHALL deduplicate notice publication and delivery attempts by notice, recipient, channel, and idempotency key, and SHALL bound retries before a final failure or DLQ state.

#### Scenario: Duplicate delivery event
- **WHEN** the same delivery event is received twice
- **THEN** the recipient is not sent two equivalent messages and the final status remains consistent

#### Scenario: Recover a transient failure
- **WHEN** Mailpit is temporarily unavailable and later recovers
- **THEN** bounded retry delivers once and records the retry count and final state

### Requirement: Communications are scoped, observable, and compatible
The system SHALL prevent cross-institution notice access, audit content metadata and exports, expose delivery metrics and W3C traces without PII, and validate versioned event contracts. Events and telemetry SHALL exclude message content, recipient contact data, secrets, SQL text, and raw exception data.

#### Scenario: Search delivery history
- **WHEN** an authorized operator searches delivery history
- **THEN** only permitted institution records are returned and the search emits an audit event, metric, and correlated trace

#### Scenario: Validate notice trace context
- **WHEN** notice publication carries a direct-service correlation UUID and W3C `traceparent`
- **THEN** valid context reaches the notice operation, is persisted with the notice and its audit entries,
  and malformed context is rejected without scheduling delivery

#### Scenario: Map provider role provenance
- **WHEN** a provider token carries the deployment's Keycloak `platform-super-admin` role
- **THEN** normalized provider authorization permits the institution-scoped notice operation only with recent MFA and an access reason

### Requirement: Communications delivery is verified from contract through Compose
The communications workstream SHALL own versioned machine contracts, compatible service-owned migrations, authorization and audit policy, event handling, and idempotency, and SHALL verify them with unit, PostgreSQL/Kafka integration, authenticated Compose end-to-end, failure-recovery, and packaged startup tests.

#### Scenario: Verify local notice delivery
- **WHEN** the communications workstream is accepted from a clean checkout
- **THEN** contracts and migrations validate, unit and integration suites cover audience and retry decisions, and the isolated Compose journey delivers once through Mailpit and the deterministic local SMS adapter

#### Scenario: Recover delivery safely
- **WHEN** the database, Kafka, Mailpit, or local SMS adapter is unavailable, an event is duplicated or poisoned, or identity, institution scope, MFA, or required reason is missing or invalid
- **THEN** publication fails closed or delivery retries within policy, poisoned work reaches the DLQ for authorized replay, and recovery does not send an equivalent message twice
