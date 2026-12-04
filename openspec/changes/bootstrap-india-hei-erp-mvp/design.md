# Design

## Context

This is a greenfield repository with no existing application modules or capability specs. The proposal and capability deltas define an India-only higher-education ERP for standalone universities, autonomous colleges, and affiliated-college networks. The repository is intentionally both the implementation home and the progress-tracking home: source, contracts, infrastructure, tests, documentation, and OpenSpec tasks are reviewed together. The design must establish strong tenant boundaries, explicit service ownership, machine-readable contracts, reliable asynchronous propagation, and a local environment that can exercise the full lifecycle. See `proposal.md` and the capability specs for the behavior contracts.

### Repository organization and progress

Implementation code lives under `services/`, shared machine-readable contracts under `contracts/`, local and delivery infrastructure under `infra/`, build conventions under `build-logic/`, and cross-cutting documentation under `docs/`. The change's `tasks.md` is the live progress tracker: implementation updates the relevant checkbox immediately after its verification passes, while OpenSpec artifacts remain the requirements and design source of truth. No generated build output, credentials, or environment-specific state is tracked.

The governed error contract is authoritative in `contracts/errors/error-catalog.yaml` and `contracts/json-schema/v1/problem.schema.json`. It is contract data, not runtime configuration: request paths use immutable catalog-backed definitions and never parse YAML or derive public identities from exception text.

## Goals / Non-Goals

**Goals:**

- Build one Gradle monorepo with coarse-grained Micronaut services and independently owned state.
- Keep every tenant-owned record institution-scoped, use UUIDs and UTC timestamps, and isolate databases, credentials, migrations, entities, and repositories by service.
- Make REST, AsyncAPI, JSON Schema, authorization, audit, KPI, and SLO contracts reviewable and testable before implementation.
- Provide at-least-once Kafka propagation with idempotent consumers, durable outbox/inbox records, bounded retries, DLQs, replay, and trace context.
- Make provider administration, local infrastructure, telemetry, CI gates, release artifacts, SBOMs, and checksums part of the MVP delivery path.
- Make per-module coverage, Docker-only reproducibility, packaged startup, authenticated end-to-end journeys, failure recovery, and correlated telemetry smoke proof blocking acceptance gates.

**Non-Goals:**

- No applicant, student, faculty, or institutional-operator frontend beyond the provider-only Angular control plane.
- No real payment gateway, SMS provider, external storage provider, or live ABC/NAD/APAAR endpoint.
- No configurable admissions form builder, generic workflow engine, cross-service SQL, shared ORM entities, or central per-request policy call.
- No affiliation inspections or renewals, production legal certification, cloud deployment, remote repository operation, or real credentials.
- Future library, online exams, placements, alumni, assets, health cards, ID cards, HR/payroll, hostel, transport, research, accreditation, scholarships, grievance, convocation, and affiliation-governance modules remain roadmap only.

## Decisions

### Service ownership and module shape

Use these deployables, each with a private database and Flyway migration set:

All Gradle modules use the organization coordinate `com.subhrodip`. Java
packages use the base namespace `com.subhrodip.placementportal`, followed by
the owning service namespace (for example,
`com.subhrodip.placementportal.gateway`). This namespace is mandatory for new
implementation, tests, examples, and generated service entry points.
Referenced Java and Kotlin packages and types use imports; fully qualified
package names are reserved for package and import declarations, enforced by
the repository `make imports` check.

| Service | Owns | Public role |
| --- | --- | --- |
| `gateway-service` | No business state | JWT validation, routing, rate limits, correlation and trace ingress |
| `platform-access-service` | Topology, tenant lifecycle, identity mapping, memberships, roles, authorization projections | Scoped institution and provider administration APIs |
| `admissions-student-service` | Applications, offers, enrolment, student registry, lifecycle | Admission and student commands/queries |
| `academics-attendance-service` | Programmes, curricula, courses, offerings, registration, sessions, attendance | Academic setup and attendance APIs |
| `finance-service` | Fee definitions, demands, payments, receipts, reconciliation | Receivables and local payment APIs |
| `assessment-result-service` | Schemes, examinations, marks, approval, publication, grades, transcripts | Assessment and transcript APIs |
| `communication-service` | Notices, templates, recipients, SMTP, local SMS state | Delivery commands and status |
| `document-service` | Object metadata, scan status, download authorization, generation coordination | Private document APIs |
| `audit-service` | Append-only audit ingestion, integrity metadata, retention, search, durable privacy workflows | Audit and privacy APIs |
| `analytics-service` | Kafka-fed non-PII KPI projections | Institution/provider analytics |
| `admin-service` | Provider BFF, replay command acknowledgements, and bundled Angular SPA | Provider-only control plane; no academic truth |

The future source tree keeps service code and tests disjoint, with only versioned contract modules shared:

```text
services/
  gateway-service/ platform-access-service/ admissions-student-service/
  academics-attendance-service/ finance-service/ assessment-result-service/
  communication-service/ document-service/ audit-service/ analytics-service/
  admin-service/{src/main,ui}/
contracts/{errors,openapi,asyncapi,json-schema,authorization,kpi,slo}/
libs/errors/
build-logic/ infra/{compose,keycloak,kafka,observability}/
```

Micronaut Data JDBC is used inside owning services. A service may consume another service's event or REST contract, but never its tables, entities, repositories, or credentials. A shared contract module contains schemas and generated types only; it does not become a shared persistence abstraction. The planned `libs/errors` module is the sole cross-cutting exception: it contains catalog-backed error definitions, problem mapping, bounded diagnostics, and telemetry helpers only, uses the `com.subhrodip.placementportal.errors` namespace, and contains no persistence, service entities, or repositories.

Replay authorization is service-owned because it carries platform-access policy and audit provenance. `ReplayAuthorization` therefore lives in `platform-access-service`; `platform-runtime` contains only generic reliability primitives and must not become a service dependency.

The provider BFF keeps replay command acknowledgements in its private PostgreSQL database. The unique key combines the replay operation, explicit global or institution scope, and caller-supplied key. An equivalent retry by the same issuer and subject returns the stored command and correlation IDs after fresh authorization. A different actor or DLQ record conflicts within the same namespace. The acknowledgement records the BFF command identity. Governed DLQ transitions, effects, and audit remain with the service that owns the replay target.

### Tenancy and identity

Every tenant-owned table carries `institution_id`; affiliation is represented as explicit institution relationships plus operating and awarding institutions. Requests resolve institution scope from the authenticated principal and approved route/context, then authorize capability, organization scope, academic scope, and workflow authority locally.

Keycloak is the single OIDC issuer. It brokers institution SAML/OIDC providers and normalizes tokens. The application principal is the immutable `(issuer, subject)` pair. Email, Aadhaar, APAAR, and roll number are attributes, never primary identity. Platform/access publishes membership and role projections so business services can fail closed without a policy round-trip. Provider super-admin global access requires MFA; every cross-tenant read, export, and mutation requires a reason and produces audit history.

### REST and asynchronous contracts

Public APIs use `/api/v1`, RFC 9457 problems, consistent pagination, correlation IDs, W3C trace propagation, and `Idempotency-Key` for retriable commands. OpenAPI is checked in and is the source for the Angular client. The gateway owns ingress behavior only; business validation remains in the owning service.

Admissions REST commands are executable contracts, not future-only descriptions. Task 4.1 owns application cycles and the application lifecycle through accepted or withdrawn; task 4.2 starts at enrolment and owns exactly-once student creation, stable application linkage, and `student.enrolled`. Typed request/response schemas and `student.application.submitted` are required before their implementations.

Every REST problem is an `application/problem+json` response with `type`, `title`, `status`, `code`, `numericCode`, `errorName`, `source`, `requestId`, `detail`, `timestamp`, and mandatory `correlationId`; `instance`, `messageKey`, and bounded `violations` are optional. In v1, `correlationId` equals `requestId`. Public detail is catalog text only and excludes stack traces, exception classes, SQL, tokens, secrets, causes, unrestricted exception messages, and raw rejected values. A single boundary translates governed exceptions and explicit framework failures to catalog entries; unexpected failures map to `UNEXPECTED_INTERNAL_ERROR`.

The error catalog assigns domain, layer, category, severity, retry policy, disclosure policy, supported transport, owner, operation, and runbook metadata. Metrics use only the bounded `service`, `code`, `errorName`, `category`, and `statusClass` labels. Logs record the identity and correlation data, logging internal causes once only for unexpected or terminal failures. Traces record bounded error identity and operation attributes. Access reasons remain audit data and are excluded from general telemetry.

The first topology slice uses flat routes `/api/v1/topology/campuses`, `/api/v1/topology/departments`, and `/api/v1/topology/relationships`. Each command is institution-scoped, idempotent, auditable, and emits a versioned topology event; each query supports bounded pagination and fail-closed scope resolution.

State propagation, audit ingestion, analytics, notifications, and integration workflows use Kafka by default. Events are CloudEvents structured JSON with AsyncAPI 3 and JSON Schema. Required envelope fields are event ID, type, source, schema version, time, aggregate ID, institution ID, actor ID, correlation ID, and causation ID. Events contain identifiers and minimal state, never PII or document bytes. Aggregate ID is the partition key when ordering matters.

Each stateful service writes business state and an outbox row in one transaction. Consumers write an inbox deduplication record with local work and acknowledge only after commit. Retries are bounded with exponential backoff and jitter and move poisoned messages to explicit DLQs. Operational retry metadata carries catalog error identity, failure class, attempts, next retry time, terminal status, correlation ID, and W3C trace context; business events never carry processing errors. Duplicate, malformed, transient, permanent, retry-exhausted, fatal, and cancellation outcomes are distinct. Fatal, cancellation, and interruption failures are not acknowledged. Replay requires operator authorization, MFA, reason, and idempotent handling. Compatibility gates require additive changes or a new API/event version.

Idempotency records are uniquely scoped by operation, principal scope, institution ID or explicit global scope, and key. The same key may be reused independently by different tenants, while duplicate retries within one namespace reproduce one business effect and one stable response.

Authorization changes use dedicated versioned identity topics (`identity.membership.v1`, `identity.role.v1`, and `identity.permission.v1`) so topology events remain topology-only.

### Core lifecycle data flows

1. An application is submitted, verified, offered, and accepted or withdrawn under the application lifecycle. A separate enrolment command creates the sole authoritative student record exactly once, links it to the application, and emits `student.enrolled`.
2. Academic setup publishes a curriculum and offering. Eligible students register; attendance sessions and corrections update shortage projections.
3. Finance creates demands and instalments. Manual or deterministic mock payment updates the receipt and reconciliation state; no real gateway is called.
4. Assessment records marks, review, moderation, approval, publication, grades, SGPA/CGPA, and correction versions. Transcript generation stores a private document reference.
5. Notices resolve audience identifiers and deliver through Mailpit or the local SMS adapter. Audit, analytics, and operational telemetry are fed through versioned events.

### Security, documents, and privacy

JWT issuer/subject mapping, signature and freshness validation, MFA assurance, deny-by-default least-privilege authorization, institution scope, reason capture, bounded rate limits, strict validation, replay protection, and fail-closed dependency handling are mandatory trust-boundary controls. No security failure may fall back to email identity, a default tenant, cached allow, anonymous access, or permissive configuration. MinIO stores private objects; document metadata, checksum, validation, and ClamAV status are owned by the document service. Downloads use short-lived authorized capabilities and are audited. No document contents enter Kafka, logs, metrics, or traces.

Audit is append-only and includes actor, institution, target, outcome, reason where required, time, correlation, and integrity metadata. Privacy notices, consent, retention holds, and data-request states are explicit records. Synthetic data is the only test and CI data.

The audit service is also the privacy authority. Durable versioned HTTP operations expose self-service verification, request status, access, portability, rectification, restriction, objection, erasure/anonymization, and consent flows plus administrator approval/rejection, holds, notice/policy/retention, transfer, processing-activity, DPIA, and breach management. Every personal-data command and event carries a privacy envelope containing purpose, jurisdiction, legal basis, notice version, consent reference when applicable, retention class, institution, installation region, and a data-subject reference. A missing or inactive policy blocks processing. Self-service requests require subject verification (or documented administrator verification), are institution-scoped and idempotent, and remain pending until an authorized platform super-admin with MFA and a recorded reason approves them. Every mutation is audited and fails closed when identity, scope, assurance, reason, policy, validation, audit, or a required dependency is unavailable. The authority executes rights through policy hooks owned by each data service.

Erasure deletes eligible personal data, irreversibly anonymizes data needed for academic, financial, statutory, or audit retention, preserves only minimal immutable audit tombstones, and refuses destructive work while a legal or operational hold is active. Exports are JSON or CSV private artifacts with a short expiry and audited download. Breach, processing-activity, DPIA, subprocessor/transfer, notice, retention, and consent records are versioned and exportable; regulator communication remains manual evidence preparation in the MVP.

India is the default installation region. An EU installation is separately deployed and cannot read, replicate, or call across the other installation without an explicit, approved, audited transfer record containing purpose, legal basis, safeguards, data categories, scope, and expiry. Kafka, logs, traces, metrics, documents, and exports use the same minimization and PII exclusion rules as REST workflows.

### Local infrastructure, persistence, and observability

Docker Compose has two isolated modes. Core mode runs the gateway, every implemented application service, PostgreSQL, Apache Kafka 4.4 in KRaft mode, Keycloak, MinIO, Mailpit, and ClamAV for fast health and functional checks. Full verification mode adds Grafana, Prometheus, Tempo, Loki, Grafana Alloy, Alertmanager, and PostgreSQL exporter and makes telemetry smoke checks mandatory. Each stateful dependency has a private named volume and health check. Keycloak imports a local realm; no production credentials are committed.

Each database has a migration-owner role and a restricted runtime role. A dedicated one-shot Docker service applies migrations before application readiness; runtime credentials cannot alter schemas, disable audit triggers, or modify audit protection. Migration tests prove existing-data compatibility as well as duplicate retry and cross-tenant idempotency behavior.

Every service exposes real Micrometer Prometheus endpoints, OpenTelemetry OTLP traces, and structured JSON logs with correlation IDs and privacy-safe redaction. W3C context crosses HTTP and Kafka. Alloy forwards logs/traces to Loki/Tempo; Prometheus scrapes applications and exporters. `pg_stat_statements` exports query IDs, counts, durations, I/O, locks, deadlocks, pool, and table/index metrics while query text stays disabled. Dashboards include trace-to-log/metric correlation and service graphs. Telemetry is complete only after a full-mode smoke request proves correlated metrics, traces, and logs plus redaction, dashboards, alerts, and seven-day local retention.

Liveness reports only process viability. Readiness fails until the service database, required migration version, Kafka, identity dependency, and any other required service dependency are available. Platform-access checks the current database connection, validates all packaged Flyway migrations with no pending migration, fetches Kafka cluster metadata, and fetches a nonempty identity JWKS on each readiness probe with bounded network waits. The local enable flag only permits probing; it never substitutes for dependency evidence. Gateway readiness cascades platform-access readiness. Health and metrics endpoints bypass business authorization and do not consume business rate-limit capacity.

Baseline objectives are API p95 under 500 ms, 5xx below 1% over 15 minutes, event propagation p95 under 60 seconds, outbox oldest row under 60 seconds, zero sustained DLQ growth, and 99.5% monthly availability. Local telemetry retention is seven days; production security/audit defaults support at least 180 days.

### Admin application packaging

The Angular 22/Material workspace lives under `admin-service`. Development runs Angular separately with an `/api` proxy to the BFF. `-PincludeAdminUi` runs `npm ci`, builds production assets, and copies them to the admin classpath. Release always enables the profile and emits the UI-containing fat JAR and OCI image. Micronaut serves classpath assets and applies index fallback only outside `/api`, `/health`, `/metrics`, and static asset paths. The SPA contains only provider controls, health, Kafka/DLQ status, audit, KPI views, and dashboard links.

### CI, packaging, and release evidence

Repository hooks run OpenSpec strict validation, formatting, OpenAPI/AsyncAPI linting, and schema checks; pre-push runs Gradle unit, architecture, and contract tests. CI remains authoritative: its `make ci` gate includes the Docker-backed PostgreSQL/Kafka Testcontainers reliability proof, while `make check` remains the Docker-free local gate. Service-container jobs cover PostgreSQL, Kafka, MinIO, Mailpit, and ClamAV; Keycloak uses the official container with `start-dev --import-realm`. A dedicated telemetry job boots the complete stack.

JaCoCo runs for every executable Gradle module and blocks both `make check` and CI below 95% line or 90% branch coverage. Every source-bearing module that contains authorization, MFA, tenant isolation, privacy, error mapping, idempotency, retry, or mutation-decision logic enforces 100% coverage for those critical branches. Only generated code and unavoidable framework bootstrap may be excluded; domain, security, persistence, and adapter code remain measured. Each measured module emits HTML and XML reports plus a concise threshold summary.

Every application image uses a multi-stage Dockerfile, a pinned minimal Java runtime, a non-root user, a read-only-compatible filesystem, and an explicit health check. Images build from a clean checkout without a host application runtime. The release matrix builds non-admin services as fat JAR, GraalVM native executable, and OCI image; admin builds UI-containing equivalents. Local and CI packaging produces CycloneDX SBOMs and SHA-256 checksums. GitHub artifact attestations are enabled only once the repository is pushed to GitHub, because trusted GitHub provenance cannot be produced locally.

The canonical full verification flow uses a unique Compose project name, rebuilds every image, starts the isolated full stack, applies one-shot migrations, waits for readiness, loads deterministic synthetic fixtures, runs authenticated lifecycle and failure-recovery journeys, asserts telemetry correlation and redaction, verifies packaged startup, and removes only its own containers, networks, volumes, and generated state.

CI delivery evidence intentionally serializes the artifact matrix (`max-parallel: 1`) so Maven/Gradle resolution and Docker builds stay within the repository's low-resource budget and avoid rate-limit storms. Native evidence waits for the complete delivery matrix, then uses its own serialized lifecycle across matching amd64 and arm64 runners. Full verification waits for both matrices before rebuilding the complete Docker stack, so no Gradle/Docker workload overlaps the native lifecycle; failed external dependency fetches are retried as failed jobs rather than multiplying concurrent builds.

Acceptance exercises `application → enrolment → registration → attendance → fee → assessment → result → transcript`, Kafka and consumer restart, duplicate and poisoned delivery, DLQ replay, database/object-storage/ClamAV/Mailpit/local-payment failures, stale projections, and bounded recovery. It also proves cross-tenant, MFA, missing-reason, expired-download, and inactive-authority denials; append-only audit under runtime credentials; and the absence of PII, document bytes, secrets, SQL text, and raw exception data from events and telemetry.

## Risks / Trade-offs

- **[Microservices coordination]** Independent databases and contracts increase delivery cost → coarse ownership, contract gates, as-many-as-needed parallelism for independent work, disjoint write scopes, independent integration verification, and end-to-end journeys constrain coordination.
- **[Provider global access]** A super-admin can expose every tenant → mandatory MFA, reason capture, fail-closed scope checks, append-only audit, and export/access alerts.
- **[At-least-once events]** Retries can create duplicates → transactional outbox, inbox deduplication, idempotency keys, aggregate partitioning, and DLQ replay rules.
- **[Local observability footprint]** The full LGTM-style stack is resource-heavy → isolate it in a telemetry job/profile while retaining health checks and a minimal developer path.
- **[Local adapters differ from production]** Mock payments, SMS, Mailpit, and local scanning do not prove provider behavior → keep adapter contracts explicit and add contract tests before any real integration is introduced.
- **[Native-image compatibility]** Reflection and UI packaging can diverge from JVM startup → include native and fat-JAR startup checks in the release matrix and keep the admin UI outside native service assumptions.

## Migration Plan

There is no existing application or data migration. Implement in these gates:

1. Create the Gradle monorepo, convention plugins, Java/Kotlin/Micronaut baselines, contract directories, Compose core/full modes, realm import, Kafka topics, buckets, migration/runtime roles, and telemetry provisioning.
2. Implement gateway/access and shared contract checks, then establish coverage gates, outbox/inbox, namespaced idempotency, health/readiness, and proven observability conventions.
3. Implement domain services in disjoint directories, with platform/access and gateway first, followed by admissions/documents, academics/attendance, finance, assessment, and communications/audit/analytics.
4. Add the admin BFF and SPA packaging, then durable privacy HTTP operations and their cross-service policy hooks.
5. Run the full authenticated lifecycle, telemetry, security, failure-injection, recovery, accessibility, and packaged-startup acceptance suites.
6. Enable release matrices, SBOM/checksum verification, native/container health checks, and later GitHub attestations.

Rollback is service-scoped: stop the affected release, replay durable outbox/DLQ work after remediation, and restore the previous OCI/JAR artifact. Published results and audit records are versioned or append-only, so rollback never deletes academic truth or audit evidence.
