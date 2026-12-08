# Design

## Context

The repository is a Gradle 9.9.1 monorepo with Java 25 and Micronaut Platform 5.2.7. It contains 11 application services, `libs/errors`, `services/platform-runtime`, and a standalone Java `infra/docker/MigrationRunner`; application/library production and test code is Java-only while build logic and one build-logic test are Kotlin. The current build convention owns Java compilation, JaCoCo thresholds, GraalVM native configuration, and the serialized delivery/native/full-verification lifecycle.

The migration has exact external compatibility as its acceptance boundary. Existing OpenSpec requirements, HTTP and event fixtures, Flyway migrations, security/privacy checks, Docker health/read-only behavior, native-image checks, and telemetry verifiers are the regression oracle.

## Goals / Non-Goals

**Goals:**

- Make all in-scope production and test source Kotlin, including the Docker migration helper, and keep Java 25 bytecode/runtime compatibility.
- Add one shared Kotlin/Micronaut convention instead of per-service build drift.
- Use coroutine-compatible Micronaut APIs while preserving blocking-resource isolation and existing externally observable behavior.
- Move JSON contracts to Micronaut Serialization and persistence hotspots to Micronaut Data only behind parity gates.
- Preserve GraalVM reachability, amd64/arm64 native OCI packaging, security/privacy fail-closed behavior, and complete OpenSpec/CI evidence.

**Non-Goals:**

- No HTTP route, OpenAPI, Kafka topic/schema, CloudEvent, database migration, tenant model, authorization policy, audit policy, telemetry label, Docker image contract, or public package rename.
- No new domain capability, data-store replacement, event-bus replacement, or service-boundary redesign.
- No indefinite Java/Kotlin production coexistence or compatibility shim layer after the cutover; `MigrationRunner` remains the OCI entrypoint by behavior, but is implemented by the new Kotlin migration-runner module.
- No coroutine adoption in infrastructure that cannot preserve cancellation, timeout, transaction, or blocking-executor semantics.

## Decisions

### 1. One cutover branch, dependency-ordered implementation

The implementation is a single OpenSpec cutover, but work proceeds in dependency order inside that branch so each layer compiles before the next is converted:

1. Gradle convention, version catalog, source-set rules, KSP, Kotlin compiler settings, coroutine/serialization/Data dependencies, and verification scripts.
2. `libs/errors`, then `services/platform-runtime`, because every service depends on them.
3. Shared service primitives and contract DTOs in gateway/platform-access, followed by admissions, academics, finance, assessment, communications, documents, audit, analytics, and admin.
4. All tests, fixtures, native-image metadata, Docker/package scripts, CI, and documentation cleanup.

This sequencing avoids a permanent dual-language state while keeping compile/test checkpoints meaningful during the single cutover.

### 2. Shared Kotlin build convention with KSP-first processing

Extend `erp.service-conventions` with Kotlin/JVM, KSP, Kotlin test integration, compiler target 25, explicit compiler flags, and source discovery for `.kt`. Apply Micronaut/Kotlin processors through KSP where supported and use kapt only for a processor proven incompatible with KSP. Pin the Kotlin and KSP plugin versions in the version catalog after resolving the compatible KSP release for Kotlin 2.4.21 and Gradle 9.9.1. Keep annotation processing configuration for any remaining Java-generated migration helper until the final Java source is removed.

The convention must configure main and test generated-source directories, incremental processing, JaCoCo class/source discovery, Kotlin nullability annotations, `all-open` behavior only for Micronaut-managed types that require it, and explicit failure when a module silently compiles Java source.

The Docker migration helper becomes a small `:infra:migration-runner` Kotlin JVM application whose source is `infra/migration-runner/src/main/kotlin/com/subhrodip/placementportal/migration/MigrationRunner.kt`. It uses package `com.subhrodip.placementportal.migration` and an `object MigrationRunner` with `@JvmStatic fun main`, preserving the `MigrationRunner` JVM entrypoint by behavior while removing the default-package Java class. `migration.Dockerfile` builds that distribution with Gradle, copies its generated installDist libraries, combines them with the selected service distribution, and keeps the existing Flyway retry, role-grant, non-root, and OCI-entrypoint behavior without invoking `javac`.

### 3. Coroutine boundary with blocking isolation

Convert HTTP controllers, filters, and service orchestration to `suspend`/coroutine-compatible APIs only where Micronaut 5 supports the existing behavior. Keep the existing reactive filter semantics at framework boundaries when required, adapting to coroutines without changing headers or response timing guarantees. JDBC, S3, ClamAV, Java HTTP clients, and other blocking work remain on the configured blocking executor via `@ExecuteOn` or an equivalent explicit dispatcher. Do not introduce global `runBlocking`, unbounded coroutine scopes, detached jobs, or cancellation-swallowing catches.

Structured concurrency owns child work. Request cancellation, timeout, downstream failure, transaction rollback, and publisher completion must terminate the same unit of work as the Java implementation.

### 4. Micronaut Serialization with fixture-first parity

Replace Jackson-bound DTO assumptions with Kotlin models and Micronaut Serialization annotations/configuration. Preserve the existing JSON names, inclusion rules, time/UUID formats, enum values, validation messages, polymorphic/event envelopes, and safe redaction. Existing contract fixtures become golden inputs and outputs. A parity harness compares canonical JSON and RFC 9457 responses before any old Java serializer/model is deleted. Jackson remains available only where a narrowly proven legacy parser is required during conversion, with a follow-up deletion task in the same cutover.

### 5. Micronaut Data modernization behind SQL and transaction parity

Convert direct JDBC repositories and stores to Micronaut Data JDBC repositories/entities where the operation maps safely to the existing SQL. Preserve explicit SQL for queries requiring PostgreSQL locks, advisory locks, append-only audit constraints, cursor ordering, JSON predicates, or specialized conflict handling. Every repository conversion gets database integration coverage comparing row counts, affected rows, null handling, locks, tenant predicates, and rollback behavior against the pre-conversion fixture. Flyway files are unchanged.

### 6. Kotlin models and Java interop policy

Use Kotlin data/sealed/value classes only when generated signatures preserve JSON and event contracts. Keep explicit visibility, constructor defaults, `@Introspected`/serialization metadata, and stable property ordering where required. Avoid exposing Kotlin synthetic methods or nullable platform types at public boundaries. No Java compatibility wrappers remain after cutover, but generated Micronaut and Kotlin metadata must be checked for native reachability and reflection-free startup.

### 7. Native, container, and CI lifecycle

Retain the existing GraalVM configuration-directory convention and extend it for Kotlin serialization, coroutine state, Micronaut Data repositories, proxies, and any reflective third-party types. For every service and both architectures, CI builds the executable, verifies its file/architecture, stages the pinned OCI image, records metadata, starts the container, and checks readiness. Docker/Testcontainers work is serialized as delivery → native → recovery-evidence → full-verification; full verification waits for delivery, native, and recovery completion. No registry publication or attestation is introduced by this migration.

### 8. Verification and cutover gates

Before removing each converted Java source, run focused Kotlin unit tests, contract fixture parity, security/privacy tests, persistence integration tests, and native reachability checks. Before merge, run `make imports`, `make check`, `make ci`, recovery/security/contract matrices, package smoke, full Docker E2E, full telemetry E2E, both native architectures, strict OpenSpec validation, and a clean-checkout audit proving zero Java source in scope and no generated tracked changes.

### 9. Non-blocking delegation and parallel work

After the shared build convention and dependency libraries are green, delegate disjoint service groups in parallel: gateway/platform-access; admissions/academics; finance/assessment; communication/document; and audit/analytics/admin. Each worker owns only its assigned service directories and tests, reports evidence, and never edits another worker's files. Independent read-only contract, security, serialization, import, and documentation reviews run concurrently. Docker-heavy delivery, native, recovery, and full-stack verification remain serialized by CI dependencies to respect the resource limit; only CPU-local conversion and focused tests are parallelized.

## Risks / Trade-offs

- **[Kotlin nullability changes overload or validation behavior]** → Define nullability explicitly at every request/event/database boundary and require fixture parity plus malformed-input tests before deleting Java models.
- **[Micronaut Serialization differs from Jackson]** → Keep canonical JSON/RFC 9457 fixtures, compare byte-normalized contracts, and block deletion of the legacy path until all differences are explained and accepted by the exact-compatibility gate.
- **[Micronaut Data changes SQL, locking, or transaction semantics]** → Preserve specialized SQL, use Testcontainers PostgreSQL scenarios for locks/rollback/tenant scope, and compare durable state and audit evidence.
- **[Coroutine cancellation leaks blocking work or spans]** → Keep structured scopes, explicit blocking dispatchers, timeout/cancellation tests, and telemetry assertions around request completion and span closure.
- **[KSP/native reachability gaps break generated beans or images]** → Validate generated sources in CI, maintain per-service reachability metadata, run both native architectures, and fail closed before artifact publication.
- **[Single cutover creates a large review surface]** → Use dependency-ordered subsystem batches, preserve the existing verification gates at each checkpoint, avoid per-file commits, and keep the daily total to at most 20–25 focused commits.
- **[External dependency rate limits prolong the matrix]** → Retain `max-parallel: 1`, avoid concurrent Docker/Gradle lifecycles, use cached/pinned dependencies, and rerun only terminal failed jobs.

## Migration Plan

1. Freeze the current contract fixtures, OpenSpec requirements, image metadata, coverage baselines, clean-checkout source counts, and migration-runner entrypoint contract.
2. Implement and verify the shared Kotlin/KSP/coroutine/serialization/Data build convention without changing service behavior.
3. Convert shared libraries and then delegate the five disjoint service groups in parallel, preserving package names and external signatures; convert each group's tests immediately after its production module.
4. Run parity gates for HTTP, JSON, events, persistence, security/privacy, telemetry, Docker, and native startup, then remove all Java source and obsolete processors/dependencies.
5. Run the full serialized delivery → native → recovery-evidence → full-verification lifecycle and clean-checkout audit. Only after every gate is green may the single cutover merge.

Rollback is a source rollback to the last green pre-cutover commit. This change does not alter Flyway migrations or data shape, so rollback does not require a database downgrade. If a post-cutover defect is discovered, stop promotion, preserve evidence, and revert the cutover before retrying the affected OpenSpec task.
