# Spec Delta

## Purpose

Defines the institution and academic organization boundaries used to isolate records, resolve authority, and scope every higher-education workflow.

## ADDED Requirements

### Requirement: Institution topology is manageable
The system SHALL represent universities, autonomous colleges, affiliated colleges, campuses, departments, operating institutions, and awarding institutions with UUID identifiers and explicit active states.

#### Scenario: Configure an affiliated network
- **WHEN** a provider creates one university, two colleges, their campuses, and departments and links the colleges to the university as awarding authority
- **THEN** the topology is returned with stable identifiers and the relationship is visible in scoped queries

#### Scenario: Reject an invalid relationship
- **WHEN** an institution is linked to itself or to an inactive awarding institution
- **THEN** the request is rejected with a validation problem and no partial relationship is stored

### Requirement: Organization scope is enforced
The system SHALL resolve each tenant-owned operation to an institution and SHALL prevent a non-global actor from reading or changing records outside its institution and permitted organizational scope.

#### Scenario: Isolate colleges
- **WHEN** a college operator requests a university or sibling-college record
- **THEN** the system returns a permission denial without revealing whether the record exists

#### Scenario: Super-admin access is auditable
- **WHEN** a platform super-admin with MFA supplies an institution scope and mutation reason
- **THEN** the operation may cross institutions and creates an auditable access record containing actor, scope, reason, and correlation ID

### Requirement: Topology commands are idempotent and consistent
The system SHALL accept an idempotency key for retriable topology commands and SHALL commit a valid topology mutation atomically with its audit and event records.

Every topology command SHALL require the exact `mfaAssurance=MFA_RECENT` field at the service command boundary; missing, null, or alternate assurance values SHALL be rejected before mutation.

#### Scenario: Reject incomplete command assurance
- **WHEN** an institution, campus, department, or relationship command omits `mfaAssurance` or supplies a value other than `MFA_RECENT`
- **THEN** the request is rejected before authorization-dependent mutation work and no topology, audit, or event row is written

#### Scenario: Duplicate institution creation
- **WHEN** the same idempotency key and equivalent command are submitted twice
- **THEN** the second request returns the original result without creating another institution or event

#### Scenario: Dependency failure
- **WHEN** event publication is unavailable after the database transaction commits
- **THEN** the command remains durable, exposes pending propagation status, and retries publication without duplicating the topology mutation

### Requirement: Topology changes are observable and compatible
The system SHALL emit versioned topology events and audit records, expose operation metrics and trace correlation, and reject incompatible contract changes without a new version.

#### Scenario: Trace and audit a topology change
- **WHEN** an authorized operator changes an affiliation relationship
- **THEN** the audit record, event, metric, and distributed trace contain the event ID, institution ID, actor ID, correlation ID, and schema version without PII

#### Scenario: Preserve consumers
- **WHEN** a proposed event change removes or changes the meaning of a required field without a new schema version
- **THEN** contract validation fails before release
