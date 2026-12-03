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
Both Docker Compose modes SHALL use pinned dependencies, private networks,
named volumes, service-owned databases, dependency health gates, example-only
credentials, isolated project names, and deterministic synthetic fixtures.

#### Scenario: Start local infrastructure
- **WHEN** a developer starts the documented compose environment
- **THEN** all required dependencies report health, local credentials come from examples rather than committed secrets, and Kafka uses the official Apache image

#### Scenario: Dependency is unhealthy
- **WHEN** a stateful dependency fails its health check
- **THEN** dependent services do not report ready and the failure is visible in logs and metrics

### Requirement: Local runtime has core and full verification modes
Core mode SHALL provision every implemented application service with
PostgreSQL, Apache Kafka 4.4 in KRaft mode, Keycloak, MinIO, Mailpit, and
ClamAV. Full verification mode SHALL add Prometheus, Grafana, Tempo, Loki,
Alloy, Alertmanager, and the PostgreSQL exporter.

#### Scenario: Run the fast core mode
- **WHEN** a developer starts core mode from a clean checkout
- **THEN** the gateway, every implemented application service, and all required
  functional dependencies become ready and the documented fast health and
  functional checks pass without starting observability backends

#### Scenario: Run the full verification mode
- **WHEN** the canonical full verification profile starts
- **THEN** it includes core mode and every required observability service and
  does not pass until mandatory telemetry smoke and correlation assertions pass

### Requirement: Application health distinguishes liveness from readiness
Every application service SHALL expose separate liveness and readiness
semantics. Liveness SHALL describe whether the process can continue. Readiness
SHALL fail while its required database, migrations, Kafka, or identity
dependency is missing, unhealthy, stale, or incompatible. Health and metrics
endpoints SHALL remain outside business authorization and rate-limit accounting.

#### Scenario: Required dependency is unavailable
- **WHEN** a service process is alive but its required database, completed
  migration state, Kafka broker, or identity dependency is unavailable
- **THEN** liveness remains truthful, readiness fails closed, and no business
  traffic is admitted to that service

#### Scenario: Local readiness requires live dependency evidence
- **WHEN** local readiness probing is enabled but a packaged migration is
  pending or invalid, Kafka metadata cannot be fetched, or the configured
  identity JWKS is unavailable or has no usable keys
- **THEN** platform-access readiness returns unavailable with bounded network
  waits, and gateway readiness also remains unavailable
- **AND** a previous successful probe or enable flag cannot make it ready

#### Scenario: Probe an operational endpoint
- **WHEN** an authorized or anonymous local probe calls a documented health or
  metrics endpoint
- **THEN** the probe is not charged to a business rate limit and is not forced
  through business authorization

### Requirement: Database migration authority is separate from runtime authority
Each service-owned database SHALL use a migration-owner role distinct from the
runtime role. Docker Compose SHALL run migrations through a dedicated one-shot
migration service before the application can become ready. Runtime credentials
SHALL NOT alter schemas, disable audit triggers, or modify audit protection.

#### Scenario: Runtime attempts schema or audit mutation
- **WHEN** an application runtime credential attempts DDL, disables an audit
  trigger, or changes audit protection
- **THEN** PostgreSQL denies the operation and the failed attempt is observable

#### Scenario: Start with pending migrations
- **WHEN** a clean or existing compatible database is started
- **THEN** the one-shot migration service applies the required migrations with
  owner credentials before the application runtime starts accepting traffic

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

#### Scenario: Native delivery capability is explicit
- **WHEN** the native-image capability check runs
- **THEN** it succeeds only when the GraalVM plugin convention and native
  executable targets are configured for every application service, and otherwise
  fails with an actionable message without treating a JVM artifact as native

#### Scenario: Native matrix evidence is complete
- **WHEN** the native delivery matrix runs
- **THEN** it builds and type-checks one executable per application service;
  task completion additionally requires reproducible OCI packaging and
  startup/readiness evidence for every native artifact

#### Scenario: Native architecture matrix is complete
- **WHEN** the native delivery matrix runs in GitHub Actions
- **THEN** it produces separately named amd64 and arm64/aarch64 executables and
  OCI images for every application service on matching architecture runners,
  with serialized low-resource execution, a bounded job timeout, and
  architecture metadata verified; each verified executable is staged into the
  non-ignored Docker build context for packaging and that temporary staging is
  removed after the matrix job, including failure paths

### Requirement: Application OCI builds are Docker-first and hardened
Every application OCI image SHALL use a multi-stage Dockerfile, a pinned
minimal Java runtime base, a non-root user, a read-only-root-filesystem-
compatible layout, an explicit health check, and no committed secret. Docker
SHALL build and start the local stack from a clean checkout without a
host-installed application runtime.

#### Scenario: Build OCI images from a clean checkout
- **WHEN** the documented Docker-only package build runs from a clean checkout
- **THEN** every application image is rebuilt reproducibly without a
  host-installed JDK, Gradle, Node, or application runtime and passes its
  non-root, read-only-filesystem-compatible startup and readiness smoke checks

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

#### Scenario: Hosted Gradle checks are resource bounded
- **WHEN** GitHub Actions runs the contract or full-verification Gradle checks
- **THEN** Gradle parallel execution and JUnit parallel execution are disabled,
  and the worker limit is one so Testcontainers jobs do not compete for local
  resources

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

#### Scenario: CI provisions repository inspection tools
- **WHEN** a hosted CI job runs `make ci` or the full verification flow
- **THEN** it installs ripgrep before repository checks and the doctor gate
  requires `rg`, so format, architecture, and telemetry checks cannot silently
  degrade when a runner image omits the tool

#### Scenario: Local check remains Docker-free
- **WHEN** a contributor runs the ordinary `make check` target without Docker
- **THEN** the Docker-free repository validation gate remains runnable, but its result does not claim the Testcontainers reliability proof

### Requirement: Security and privacy evidence is matrixed
The repository SHALL keep synthetic, fail-closed evidence for tenant isolation,
MFA and reason enforcement, inactive authority, expired downloads, append-only
audit protection, and redaction of PII, document bytes, SQL text, secrets, and
raw exceptions.

#### Scenario: Validate the security matrix
- **WHEN** the security-matrix gate runs
- **THEN** it validates the fixture decisions and registered unit/integration
  evidence for each trust-boundary and redaction case without treating a
  missing runtime proof as success

### Requirement: Executable modules enforce coverage thresholds
Every executable Gradle module SHALL require at least 95% line coverage and 90%
branch coverage. Every source-bearing Gradle module that contains authorization,
MFA, tenant isolation, privacy, error mapping, idempotency, retry, or
mutation-decision logic, including library modules, SHALL enforce 100% branch
coverage for that critical logic. Coverage verification SHALL block `make
check`, `make ci`, and required CI jobs.

#### Scenario: A module misses a threshold
- **WHEN** an executable module falls below a general threshold or any
  source-bearing module leaves a critical branch uncovered
- **THEN** local and CI verification fail with the module, metric, actual
  coverage, and required coverage in the summary

### Requirement: Coverage reports and exclusions are governed
Every executable Gradle module and every source-bearing module containing
critical logic SHALL produce JaCoCo HTML and XML reports and a concise threshold
summary. Only generated code and unavoidable framework bootstrap MAY be
excluded; domain, security, persistence, and adapter code SHALL NOT be excluded.

#### Scenario: Coverage exclusion is reviewed
- **WHEN** code is excluded from coverage measurement
- **THEN** the exclusion check accepts only generated code or unavoidable
  framework bootstrap and rejects an exclusion for domain, security,
  persistence, or adapter code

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

### Requirement: Full local verification owns its isolated lifecycle
The canonical full verification command SHALL rebuild application images, start
an isolated full-mode stack, run one-shot migrations, wait for readiness,
execute authenticated end-to-end journeys, verify telemetry and correlation,
and tear down only its own Compose project and named volumes.

#### Scenario: Run the canonical full verification flow
- **WHEN** full verification runs from a clean checkout
- **THEN** it proves packaged OCI startup, migrations, authenticated functional
  behavior, telemetry, and readiness before reporting success

#### Scenario: Recover a duplicate lifecycle delivery
- **WHEN** the authenticated lifecycle journey repeats an enrolment or attendance
  command and restarts the analytics consumer after its source event is
  published
- **THEN** the original business identifiers remain stable, the projection
  remains fresh without an additional count, and the journey records the shared
  correlation and trace context for the recovery evidence

#### Scenario: Tear down an isolated verification stack
- **WHEN** full verification succeeds or fails
- **THEN** cleanup targets only the invocation's explicit Compose project and
  volumes and leaves unrelated projects and volumes unchanged
