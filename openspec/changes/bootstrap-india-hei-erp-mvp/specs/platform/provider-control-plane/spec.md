# Spec Delta

## Purpose

Defines the provider administration surface for institution topology, identity metadata, operational health, audit, and KPI visibility without owning academic truth.

## ADDED Requirements

### Requirement: The control plane exposes provider operations
The system SHALL provide authorized provider screens and APIs for institution topology, IdP configuration metadata, service health, Kafka and DLQ status, audit search, KPI views, and links to provisioned dashboards.

#### Scenario: View provider health
- **WHEN** a provider super-admin with MFA opens the control plane
- **THEN** the system shows scoped service health, broker/DLQ status, audit search, and KPI views using versioned APIs

#### Scenario: Reject academic mutation
- **WHEN** a control-plane user attempts to edit marks or attendance through the provider UI
- **THEN** the system exposes no such mutation and the API rejects the unsupported operation

### Requirement: Admin access is globally privileged but controlled
The system SHALL require the provider super-admin role and MFA for global administration, require a reason for cross-tenant reads, exports, and mutations, and display the active institution scope.

#### Scenario: Tenant isolation in the UI
- **WHEN** an institution operator signs in
- **THEN** the control plane shows only permitted institution and organization data and hides global controls

#### Scenario: Missing reason
- **WHEN** a super-admin attempts a cross-tenant export without a reason
- **THEN** the export is denied and no data is returned

### Requirement: The packaged SPA serves safely
The system SHALL serve the production SPA with index fallback only for non-API, non-health, non-metrics, and non-static-asset paths, while preserving API and asset error semantics.

#### Scenario: Deep link
- **WHEN** an authorized user loads a control-plane route directly
- **THEN** the SPA entry point is returned without intercepting `/api`, `/health`, `/metrics`, or a missing asset

#### Scenario: Duplicate admin command
- **WHEN** the admin UI retries a topology command with the same idempotency key
- **THEN** the original result is shown once and the audit trail contains one mutation

### Requirement: Admin operations are observable and contract-checked
The system SHALL generate the admin client from the checked-in REST contract and SHALL emit audit events, metrics, and traces for searches, exports, mutations, health views, and failed dependency calls.

#### Scenario: Contract or dependency failure
- **WHEN** a generated client is incompatible or Kafka health cannot be read
- **THEN** CI rejects incompatible contracts or the UI shows a correlated dependency error without exposing secrets, and the event/schema version remains explicit
