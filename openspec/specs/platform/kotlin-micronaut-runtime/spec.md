# platform/kotlin-micronaut-runtime Specification

## Purpose
This capability defines the Kotlin-first Micronaut runtime and build contract for every JVM module in the placement portal. It makes the language migration observable and verifiable while preserving existing external behavior, security boundaries, data semantics, and delivery artifacts.

## Requirements

### Requirement: All in-scope JVM modules are Kotlin-first
Every application service, shared JVM library, the Docker migration helper, production source, and test source in the repository SHALL compile from Kotlin sources under the pinned Gradle, Java, Kotlin, and Micronaut baseline, with no Java source remaining in scope after the cutover.

#### Scenario: Clean source closure
- **WHEN** the repository is checked after migration
- **THEN** all in-scope `src/main` and `src/test` implementation files plus `infra/migration-runner/src/main/kotlin/com/subhrodip/placementportal/migration/MigrationRunner.kt` are Kotlin, the build resolves one pinned Kotlin toolchain, the packaged main remains `com.subhrodip.placementportal.migration.MigrationRunner`, and no Java source is compiled by an application, library, or migration-runner module

#### Scenario: Deterministic generated code
- **WHEN** a clean checkout runs the standard build and annotation/symbol processing
- **THEN** generated sources are reproducible, remain outside tracked source roots, and the checkout is clean after tests and packaging

### Requirement: HTTP contracts remain compatible
Migrated Micronaut endpoints SHALL preserve every existing route, method, status code, response header, error shape, JSON field name, null/default rule, validation outcome, pagination rule, and correlation/trace header while allowing coroutine-compatible endpoint implementations.

#### Scenario: Existing success contract
- **WHEN** an existing authenticated request is sent with the same headers and body
- **THEN** the migrated service returns the same status, headers, JSON shape, field values, and tenant-scoped result as the Java baseline

#### Scenario: Existing failure contract
- **WHEN** a malformed, unauthenticated, unauthorized, stale-MFA, missing-reason, invalid-tenant, or downstream-failure request is sent
- **THEN** the migrated service returns the same RFC 9457 error identity and safe disclosure while failing closed

### Requirement: JSON serialization remains wire-compatible
Micronaut Serialization-backed Kotlin models SHALL preserve the existing Jackson contract fixtures, including naming, UUID/time precision, enum values, absent versus explicit null fields, unknown-field handling, validation messages, and event payload redaction.

#### Scenario: Contract fixture parity
- **WHEN** every existing HTTP and event fixture is serialized and deserialized through the migrated code
- **THEN** the canonical JSON comparison passes without adding PII, document bytes, SQL text, or unstable fields

#### Scenario: Invalid payload handling
- **WHEN** a payload violates an existing type, length, enum, required-field, or cross-field rule
- **THEN** deserialization or validation rejects it with the existing governed error contract and no partial mutation

### Requirement: Event and delivery contracts remain compatible
Kotlin coroutine and Kafka implementations SHALL preserve existing CloudEvent fields, schema versions, topics, keys, headers, correlation/causation propagation, idempotency behavior, retry bounds, outbox/inbox ordering, and authorized DLQ semantics.

#### Scenario: Successful event delivery
- **WHEN** a migrated service handles an existing command or projection event
- **THEN** it emits the same event type, schema version, safe payload, topic/key/header set, and correlation context exactly once

#### Scenario: Duplicate or failed delivery
- **WHEN** the same message is delivered again or a dependency fails
- **THEN** idempotency, transaction rollback, bounded retry, poison handling, and authorized replay produce the same durable state and audit outcome

### Requirement: Persistence semantics remain safe and compatible
Micronaut Data-backed Kotlin persistence SHALL preserve existing migration history, table and column meaning, tenant predicates, transaction boundaries, isolation/locking behavior, uniqueness constraints, pagination cursors, and append-only audit rules.

#### Scenario: Schema-preserving cutover
- **WHEN** a clean stack starts with the existing Flyway history and migrated repositories
- **THEN** migrations apply without drift, ownership boundaries remain service-local, and existing read/write journeys produce equivalent rows and indexes

#### Scenario: Transaction and lock failure
- **WHEN** a transaction, constraint, lock, or database dependency fails
- **THEN** the migrated code rolls back the same unit of work, does not leak data across tenants, and emits the same governed failure/audit evidence

### Requirement: Security and privacy remain fail-closed
The migration SHALL preserve issuer/subject validation, tenant and institution scope, MFA freshness, access reasons, authorization decisions, audit immutability, download expiry, secret handling, and PII/document/SQL exclusion across HTTP, events, logs, metrics, and traces.

#### Scenario: Missing or ambiguous trust input
- **WHEN** identity, scope, MFA, reason, validation, audit, or a required dependency is missing, stale, invalid, ambiguous, or unavailable
- **THEN** the migrated path denies or fails closed without falling back to email identity, a default tenant, cached authorization, anonymous access, or a prior successful decision

#### Scenario: Safe telemetry and audit
- **WHEN** an authorized or denied operation is recorded
- **THEN** only permitted bounded identifiers and correlation context are emitted, while secrets, personal values, document bytes, SQL text, and raw exceptions remain absent

### Requirement: Native and OCI delivery remains reproducible
Every migrated application SHALL produce verifiable JVM packaging plus amd64 and arm64 native executables and architecture-correct OCI images that start, become ready, run as non-root, and retain the existing read-only/health/SBOM/checksum constraints.

#### Scenario: Native matrix success
- **WHEN** the serialized CI native matrix builds each service for amd64 and arm64
- **THEN** executable metadata, image architecture, startup/readiness, reachability metadata, and artifact checks pass for every service

#### Scenario: Native reachability failure
- **WHEN** a Kotlin serialization, reflection, coroutine, proxy, or Micronaut-generated type is not reachable in native compilation
- **THEN** the build fails before publication and the missing metadata/test evidence is added without weakening runtime security or packaging gates

### Requirement: Observability and lifecycle evidence remain complete
The migrated stack SHALL preserve correlation across logs/traces/events, bounded metric labels, readiness and SLO evidence, and the serialized low-resource CI lifecycle, with OpenSpec installed and validated in CI.

#### Scenario: Full telemetry verification
- **WHEN** the isolated full stack runs the authenticated end-to-end journey
- **THEN** Prometheus, Tempo, Loki, dashboards, alerts, retention, correlation, privacy, and telemetry smoke checks pass with no forbidden labels or content

#### Scenario: Resource-bounded lifecycle
- **WHEN** CI executes delivery, native, recovery-evidence, and full-verification jobs
- **THEN** dependency/build/Docker/Testcontainers work follows serialized delivery → native → recovery-evidence → full-verification gates, and failed external fetches can be retried without multiplying concurrent resource use

### Requirement: Kotlin verification gates replace Java assumptions
The repository SHALL verify Kotlin source, imports, nullability-sensitive behavior, coroutine cancellation/error paths, JUnit 5/Testcontainers coverage, contract/security/recovery evidence, and full clean-checkout reproducibility before the cutover is accepted.

#### Scenario: Quality gate
- **WHEN** `make check`, `make ci`, `make imports`, contract/security/recovery checks, and native/package verification run
- **THEN** all configured coverage thresholds and fail-closed assertions pass with no Java-only compiler or test assumptions

#### Scenario: Coroutine cancellation and blocking isolation
- **WHEN** a coroutine endpoint is cancelled, times out, or invokes JDBC/object storage/ClamAV work
- **THEN** cancellation and failure propagate safely, blocking work stays on the configured blocking executor, and no request or transaction is leaked
