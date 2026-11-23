# Spec Delta

## Purpose

Defines reproducible local infrastructure and delivery evidence so the greenfield ERP can be built, tested, packaged, and verified consistently.

## ADDED Requirements

### Requirement: Java coordinates use the organization namespace
The system SHALL use `com.subhrodip` as the Gradle group and
`com.subhrodip.placementportal` as the base Java package for implementation,
tests, generated entry points, and packaged service artifacts.

#### Scenario: Create a service module
- **WHEN** a service or test package is added
- **THEN** its coordinates and package declarations use the `com.subhrodip` namespace and no pre-canonical namespace is introduced

### Requirement: Local dependencies are reproducible
The system SHALL provision pinned PostgreSQL, Apache Kafka 4.4 in KRaft mode, Keycloak, MinIO, Mailpit, ClamAV, and the observability stack with private named volumes and health checks for stateful dependencies.

#### Scenario: Start local infrastructure
- **WHEN** a developer starts the documented compose environment
- **THEN** all required dependencies report health, local credentials come from examples rather than committed secrets, and Kafka uses the official Apache image

#### Scenario: Dependency is unhealthy
- **WHEN** a stateful dependency fails its health check
- **THEN** dependent services do not report ready and the failure is visible in logs and metrics

### Requirement: Builds produce verifiable artifacts
The system SHALL build every non-admin service as a fat JAR, GraalVM native executable, and OCI image, build the admin UI-containing JAR and image, and produce CycloneDX SBOMs and SHA-256 checksums.

#### Scenario: Verify a release artifact
- **WHEN** a release job completes
- **THEN** startup or container health, checksum, SBOM, and artifact digest evidence is available for every required output

#### Scenario: Admin packaging
- **WHEN** the `includeAdminUi` profile is enabled
- **THEN** the Angular production build is generated and served from the admin service classpath without intercepting API routes

### Requirement: Quality gates are authoritative
The system SHALL run OpenSpec strict validation, formatting, REST/AsyncAPI/schema contract checks, unit and architecture tests, and end-to-end contract tests in CI even when local hooks are bypassed.

#### Scenario: Incompatible contract
- **WHEN** a REST or event change breaks a consumer contract
- **THEN** the CI gate fails and no release artifact is published

#### Scenario: Synthetic test data
- **WHEN** tests or CI run
- **THEN** they use synthetic data only and fail if secrets or production PII are introduced

### Requirement: Delivery failures are diagnosable and compatible
The system SHALL expose build and verification logs, correlate integration failures with telemetry, retain artifact provenance metadata, and use new API/event versions for incompatible changes.

#### Scenario: Test dependency restart
- **WHEN** Kafka or a service restarts during an integration journey
- **THEN** the test verifies recovery, idempotent processing, and evidence of the affected trace, metric, and log without accepting duplicate business state
