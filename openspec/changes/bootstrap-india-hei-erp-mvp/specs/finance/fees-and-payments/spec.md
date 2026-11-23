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
The system SHALL prevent cross-institution finance access, audit demands, concessions, payments, exports, and reconciliation, expose collection metrics and W3C traces, and version compatible contracts.

#### Scenario: Reconcile after dependency recovery
- **WHEN** the accounting projection is unavailable during payment success and later recovers
- **THEN** reconciliation retries from durable state without duplicate balance changes, and the delay is visible in metrics and audit history
