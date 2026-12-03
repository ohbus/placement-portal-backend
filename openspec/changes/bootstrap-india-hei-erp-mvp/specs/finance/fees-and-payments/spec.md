# Spec Delta

## Purpose

Defines institution-scoped student receivables, deterministic local payment simulation, receipts, concessions, and reconciliation states for the academic MVP.

## ADDED Requirements

### Requirement: Fee demands are calculable and versioned
The system SHALL define fee structures, demands, instalments, concessions, due dates, and outstanding balances with explicit institution, academic, and student scope.

#### Scenario: Create a demand
- **WHEN** an authorized operator applies an active fee structure to an eligible student
- **THEN** the system creates one demand with line items, due dates, concession effects, and a deterministic outstanding balance

#### Scenario: Reject invalid concession
- **WHEN** a concession exceeds the applicable amount or is applied outside its authority or institution
- **THEN** the demand is rejected without changing the receivable

### Requirement: Eligibility projections are service-owned and idempotent
The finance service SHALL accept an institution-scoped, authorized operator command to project a student's term eligibility with a future expiry, persist the projection, and audit it transactionally.

#### Scenario: Project an eligible student
- **WHEN** an authorized finance operator submits a valid eligibility projection
- **THEN** the projection is available to demand validation and a duplicate retry does not create another mutation or audit event

### Requirement: Payments produce controlled receipts
The system SHALL support manual receipts and deterministic local mock payments, record pending, succeeded, failed, and reconciled states, and SHALL never call a real payment gateway in the MVP.

#### Scenario: Successful mock payment
- **WHEN** a valid payment request uses the local deterministic adapter
- **THEN** the demand balance, receipt, payment state, and audit record update consistently

#### Scenario: Failed payment
- **WHEN** the adapter returns a configured failure
- **THEN** the payment is marked failed, the demand remains outstanding, and a retryable result is exposed without a receipt for collected funds

### Requirement: Payment callbacks and commands are idempotent
The system SHALL deduplicate payment commands and callbacks by idempotency key and provider reference, and SHALL reject conflicting reuse.

#### Scenario: Duplicate callback
- **WHEN** the same successful callback is delivered twice
- **THEN** one payment and one receipt affect the balance and the second delivery is acknowledged as a duplicate

#### Scenario: Conflicting callback
- **WHEN** a provider reference is reused with a different amount or student
- **THEN** the system quarantines the callback, raises an audit event, and does not alter the receivable

### Requirement: Finance is scoped, auditable, and observable
The system SHALL prevent cross-institution finance access, audit demands, concessions, payments, exports, and reconciliation, expose collection metrics and W3C traces, and version compatible contracts. Events and telemetry SHALL exclude PII, payment credentials, secrets, SQL text, and raw exception data.

#### Scenario: Deny an otherwise authorized actor from another institution
- **WHEN** an actor with valid identity, required role, MFA, and reason submits a fee structure, demand, instalment, payment, callback, manual receipt, or outbox replay for a different institution
- **THEN** the finance boundary returns forbidden before accessing storage or changing finance state

#### Scenario: Reconcile after dependency recovery
- **WHEN** the accounting projection is unavailable during payment success and later recovers
- **THEN** reconciliation retries from durable state without duplicate balance changes, and the delay is visible in metrics and audit history
- **AND** each failed accounting delivery attempt records only its bounded retry or DLQ outcome and a system actor in finance audit history

#### Scenario: Persist payment trace context
- **WHEN** a payment request carries a valid correlation UUID and W3C `traceparent`
- **THEN** the bounded context is persisted with the finance audit and outbox records, while malformed or partial context fails before payment mutation

#### Scenario: Correlate privacy-safe finance logs
- **WHEN** finance records a payment outcome or accounting delivery retry
- **THEN** the service emits a structured log containing the bounded outcome, institution/demand/event identifiers, and valid correlation/trace context when present
- **AND** the log excludes amounts, provider references, reasons, credentials, PII, SQL text, and raw exception data

### Requirement: Finance delivery is verified from contract through Compose
The finance workstream SHALL own versioned machine contracts, compatible service-owned migrations, authorization and audit policy, event handling, and idempotency, and SHALL verify them with unit, PostgreSQL/Kafka integration, authenticated Compose end-to-end, failure-recovery, and packaged startup tests.

#### Scenario: Verify fees and deterministic payments
- **WHEN** the finance workstream is accepted from a clean checkout
- **THEN** contracts and migrations validate, unit and integration suites cover calculation, payment, callback, and reconciliation decisions, and the isolated Compose journey changes one balance once without invoking an external provider

#### Scenario: Recover finance safely
- **WHEN** the database, Kafka, accounting projection, or local payment adapter is unavailable, a callback or event is duplicated or poisoned, or identity, institution scope, authority, MFA, or required reason is missing or invalid
- **THEN** mutations fail closed or retry within policy, conflicts are quarantined, poisoned work reaches the DLQ for authorized replay, and recovery does not duplicate balances, payments, or receipts
