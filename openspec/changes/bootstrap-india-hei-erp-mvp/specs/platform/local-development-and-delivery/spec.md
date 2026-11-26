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

### Requirement: JVM source uses imports for package references
The system SHALL use import declarations for referenced Java and Kotlin
packages and types. Fully qualified package names SHALL appear only in package
or import declarations.

#### Scenario: Validate JVM source style
- **WHEN** the repository import check runs
- **THEN** it fails with file and line evidence for every fully qualified package reference outside a package or import declaration

### Requirement: Repository changes use the governed workflow
The repository SHALL treat OpenSpec as the source of truth and SHALL require
the Ponytail full workflow for every implementation, review, refactor, and
dependency decision. Before code changes, the affected OpenSpec artifacts and
callers SHALL be reviewed; the smallest complete implementation SHALL be
chosen; and the stated task verification SHALL pass before its checkbox is
marked complete. Security behavior SHALL follow the fail-closed requirement
and SHALL not add permissive fallbacks.

#### Scenario: Review before implementation
- **WHEN** a contributor changes behavior, contracts, security, or dependencies
- **THEN** the affected OpenSpec artifacts are reviewed first, the change is
  kept within their scope, and Ponytail review findings are fixed or explicitly
  recorded before implementation is handed off

#### Scenario: Reject an unverified shortcut
- **WHEN** a change relies on a default identity, tenant, scope, authorization,
  dependency result, or unverified task outcome
- **THEN** review and repository checks reject it rather than accepting a
  permissive fallback or incomplete task

### Requirement: Request context has one ingress owner
The gateway MAY generate absent `X-Correlation-Id` and `traceparent` only at
gateway ingress. Direct `/api/v1` requests SHALL provide a valid UUID and valid
W3C `traceparent`.

#### Scenario: Gateway supplies absent context
- **WHEN** a request enters the gateway without either context header
- **THEN** the gateway adds a valid UUID and W3C `traceparent` before forwarding

#### Scenario: Platform rejects invalid context
- **WHEN** a direct platform `/api/v1` application request omits or contains
  malformed context
- **THEN** it returns governed `MALFORMED_REQUEST` before service or audit work
  and does not replace or forward the context

### Requirement: Delegated work is actively scheduled
The repository SHALL use delegation-first operation. As many concurrent
subagents as necessary SHALL run to parallelize independent in-scope tasks;
delegated write scopes SHALL remain disjoint, and the parent SHALL
independently verify the integrated result.

#### Scenario: Maintain active delegation
- **WHEN** independent in-scope tasks are available for parallel execution
- **THEN** as many subagents as necessary remain active to parallelize them,
  completed agents are closed promptly, and no two workers receive overlapping
  write scopes

### Requirement: Delegated work has disjoint scopes
Delegated implementation, verification, and specification work SHALL use
non-overlapping write scopes. The same work SHALL NOT be assigned twice.

#### Scenario: Assign independent work
- **WHEN** work is delegated to multiple subagents
- **THEN** each assignment names a disjoint scope and no two workers edit the
  same files or duplicate the same task

### Requirement: Delegated workers edit their assigned scope
When spawned, delegated workers SHALL understand that they are
implementation/review workers. They SHALL edit their assigned files directly,
never require another delegation layer, never perform orchestration, and
report paths, tests, and findings to the parent.

#### Scenario: Execute delegated work
- **WHEN** a worker receives an assignment
- **THEN** it works directly within its assigned scope and reports the result
  to the parent without spawning or requiring another worker

### Requirement: The parent owns orchestration and verification
The parent agent alone SHALL orchestrate delegated work and SHALL independently
verify the integrated result.

#### Scenario: Verify delegated work
- **WHEN** delegated work is integrated
- **THEN** the parent independently runs the required checks and reviews the
  combined result before handoff

### Requirement: Verified work is committed in focused chunks
After the parent independently verifies a meaningful implementation,
specification, or documentation chunk, the parent SHALL commit that chunk with
a focused conventional commit message. The handoff SHALL record the commit and
the checks that passed, and a verified completed chunk SHALL NOT be left
uncommitted.

#### Scenario: Record a verified chunk
- **WHEN** a meaningful delegated chunk passes its required checks and the
  parent verifies the integrated result
- **THEN** the parent creates a focused conventional commit and records its
  commit identifier and verification checks in the handoff

#### Scenario: Reject an uncommitted completion
- **WHEN** a worker reports a completed chunk without a parent commit and
  verification record
- **THEN** the handoff treats the chunk as incomplete until the parent verifies
  it, commits it, and records the evidence

### Requirement: Ponytail review closure is iterative
Ponytail SHALL perform every first-pass review and verification. Every Ponytail
finding SHALL be critically assessed; every valid Must/Should finding SHALL be
fixed; then the connected implementation and specs SHALL be re-reviewed. This
critical review/fix/review loop SHALL repeat until Ponytail reports no valid
Must/Should fixes and the result is ship-ready.

#### Scenario: Close a review cycle
- **WHEN** Ponytail reports review findings for connected implementation or
  specs
- **THEN** every finding is critically assessed, every valid Must/Should
  finding is fixed, and the connected implementation and specs are re-reviewed
  until no valid Must/Should fixes remain and the result is ship-ready; a valid
  unresolved finding SHALL NOT be waived

### Requirement: Local dependencies are reproducible
The system SHALL provision pinned PostgreSQL, Apache Kafka 4.4 in KRaft mode, Keycloak, MinIO, Mailpit, ClamAV, and observability services with private volumes and health checks.

#### Scenario: Start local infrastructure
- **WHEN** a developer starts the documented compose environment
- **THEN** all required dependencies report health, local credentials come from examples rather than committed secrets, and Kafka uses the official Apache image

#### Scenario: Dependency is unhealthy
- **WHEN** a stateful dependency fails its health check
- **THEN** dependent services do not report ready and the failure is visible in logs and metrics

### Requirement: Non-local configuration fails closed
The gateway, platform-access, and admin base configurations SHALL require
non-local security, dependency, and telemetry endpoints explicitly. Only the
selected `local` profile MAY supply synthetic localhost endpoints.

Non-local profiles SHALL require `OTEL_EXPORTER_OTLP_ENDPOINT` and
`MFA_ASSURANCE_SOURCE=authenticator-backed`. The local profile MAY use
`MFA_ASSURANCE_SOURCE=synthetic-test-only`; all other profiles SHALL fail closed
when required values are absent.

#### Scenario: Missing production configuration
- **WHEN** a non-local service starts without a JWT issuer, JWKS URL, API audience, database endpoint, Kafka endpoint, OTLP endpoint, or MFA assurance source
- **THEN** startup fails closed rather than connecting to an implicit localhost or example-credential dependency

#### Scenario: Local synthetic security is not production evidence
- **WHEN** the local Compose profile starts with the imported Keycloak realm
- **THEN** the realm's password-backed `mfa_assurance=MFA_RECENT` claim is marked `synthetic-test-only`, and deployment documentation states that production requires authenticator-backed assurance

### Requirement: Builds produce verifiable artifacts
The system SHALL build every non-admin service as a fat JAR, GraalVM native executable, and OCI image, build the admin UI-containing JAR and image, and produce CycloneDX SBOMs and SHA-256 checksums.

#### Scenario: Verify a release artifact
- **WHEN** a release job completes
- **THEN** startup or container health, checksum, SBOM, and artifact digest evidence is available for every required output

#### Scenario: Admin packaging
- **WHEN** the `includeAdminUi` profile is enabled
- **THEN** the Angular production build is generated and served from the admin service classpath without intercepting API routes

### Requirement: Shared Gradle output operations are serialized
The repository SHALL serialize `test`, `integration-test`, `build`, `clean`, and
self-check Gradle-writing operations with a repository-local portable lock.
The lock SHALL use an atomic directory creation primitive, clean up on normal
completion and handled termination, and SHALL NOT serialize unrelated contract,
OpenSpec, documentation, or infrastructure checks.

#### Scenario: Concurrent Gradle output operations
- **WHEN** two supported Make targets need to mutate the same checkout's Gradle
  build or test-report output
- **THEN** one target waits for the repository lock, the other completes and
  releases it, and neither invocation concurrently mutates shared output

#### Scenario: Gradle operation fails or is interrupted
- **WHEN** a locked Gradle target fails or receives a handled termination signal
- **THEN** the lock is removed before the target exits and the target preserves
  the Gradle command's failure status

#### Scenario: Unrelated checks run concurrently
- **WHEN** contract, OpenSpec, documentation, or infrastructure checks run
  alongside a Gradle output operation
- **THEN** those checks do not acquire the Gradle output lock

### Requirement: Quality gates are authoritative
The system SHALL run OpenSpec strict validation, formatting, REST/AsyncAPI/schema contract checks, unit and architecture tests, end-to-end contract tests, and the PostgreSQL/Kafka Testcontainers reliability integration tests in CI even when local hooks are bypassed. The ordinary `make check` target MAY remain Docker-free for local validation, but it SHALL NOT be treated as the complete CI-equivalent gate.

#### Scenario: Incompatible contract
- **WHEN** a REST or event change breaks a consumer contract
- **THEN** the CI gate fails and no release artifact is published

#### Scenario: Synthetic test data
- **WHEN** tests or CI run
- **THEN** they use synthetic data only and fail if secrets or production PII are introduced

#### Scenario: CI includes database reliability proof
- **WHEN** the authoritative `make ci` gate runs
- **THEN** it executes the explicit Docker-backed PostgreSQL/Kafka Testcontainers integration target and fails if that proof cannot run or fails

#### Scenario: Local check remains Docker-free
- **WHEN** a contributor runs the ordinary `make check` target without Docker
- **THEN** the Docker-free repository validation gate remains runnable, but its result does not claim the Testcontainers reliability proof

### Requirement: Delivery failures are diagnosable and compatible
The system SHALL expose build and verification logs, correlate integration failures with telemetry, retain artifact provenance metadata, and use new API/event versions for incompatible changes.

#### Scenario: Test dependency restart
- **WHEN** Kafka or a service restarts during an integration journey
- **THEN** the test verifies recovery, idempotent processing, and evidence of the affected trace, metric, and log without accepting duplicate business state

### Requirement: The application profile has an authenticated synthetic E2E gate
The system SHALL provide a documented local Compose E2E command that uses the
imported synthetic Keycloak realm, exercises gateway ingress through a topology
mutation, verifies idempotent retry, and proves the resulting outbox event is
published to the versioned Kafka topic.

#### Scenario: Authenticated topology journey
- **WHEN** the local application profile is healthy and the E2E command runs
- **THEN** a synthetic provider token can create one institution and topology
  records through the gateway, a repeated idempotency key returns one result,
  exactly one idempotency row and outbox row exist for that mutation, the
  campus event is observable on Kafka, and exactly one matching audit record
  contains the same correlation ID and trace context without PII

#### Scenario: E2E gate is truthful
- **WHEN** the authenticated E2E command reports success
- **THEN** the application services are the Compose-managed instances from the
  documented profile, the database mutation and outbox publication are both
  verified with bounded database and Kafka checks, and no port-occupied or
  stale manually mounted process can satisfy the health checks

#### Scenario: Global access reason is missing
- **WHEN** the same provider token requests a global institution read without
  an access reason
- **THEN** the request is denied with the cataloged reason-required problem and
  no institution data is returned
