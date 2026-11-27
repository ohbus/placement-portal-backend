# Tasks

Implementation namespace: all Gradle modules use group `com.subhrodip`, and
all Java implementation and test packages use
`com.subhrodip.placementportal.<service>`.
All referenced JVM packages and types use imports; fully qualified names are
allowed only in package and import declarations and are checked by `make imports`.

## 1. Specification and contract gate

- [x] 1.1 Create checked-in OpenAPI, AsyncAPI 3, JSON Schema, CloudEvents, authorization-matrix, KPI-catalog, and SLO-catalog directories from the approved capability specs; verify OpenAPI/AsyncAPI/schema lint and compatibility checks pass.
- [x] 1.2 Record the ownership map, institution-scope rules, required audit events, idempotency keys, retry/DLQ policies, and PII exclusions for every public command and event; verify each capability has an owner and contract entry.
- [x] 1.3 Add contract fixtures for standalone university, affiliated university with two colleges, cross-tenant denial, super-admin MFA, duplicate commands/events, dependency recovery, and published-result correction; verify fixtures validate against the schemas.
- [x] 1.4 Add repository-controlled pre-commit and pre-push hooks for OpenSpec strict validation, formatting, contract linting, unit tests, architecture tests, and contract tests; verify CI runs the same checks when hooks are bypassed.
- [x] 1.5 Move detailed architecture, development, operations, orchestration, and progress guidance into `docs/`; verify links resolve and `tasks.md` remains the only progress tracker.
- [x] 1.6 Add GitHub-style `CONTRIBUTING.md` and concise README steering files to every repository-owned directory; verify each README points contributors to the correct local rules without duplicating detailed documentation.

## 2. Repository and platform foundation

- [x] 2.1 Establish the Gradle 9.9.1 multi-project build, wrapper, version catalog, convention plugins, Java 25 toolchains, Kotlin 2.4.21, Micronaut Platform 5.2.7, and service module directories; verify a clean build resolves the pinned versions.
- [x] 2.2 Add service-level configuration, UTC/UUID conventions, Flyway migration conventions, separate database credentials, and architecture rules forbidding cross-service SQL, shared entities, and shared repositories; verify architecture tests fail on an intentional ownership violation.
- [x] 2.3 Add Docker Compose for PostgreSQL, Apache Kafka 4.4 KRaft, Keycloak, MinIO, Mailpit, ClamAV, health checks, private named volumes, and example-only credentials; verify a clean local start reaches healthy dependency status.
- [x] 2.4 Add the imported local Keycloak realm, broker configuration metadata, Kafka topics and DLQs, MinIO buckets, and PostgreSQL extensions including pg_stat_statements; verify realm import, topic creation, bucket privacy, and extension availability.
- [x] 2.5 Add Micrometer, OpenTelemetry OTLP, structured logging, W3C HTTP/Kafka propagation, Prometheus scraping, Alloy-to-Loki/Tempo forwarding, Grafana datasources/dashboards, Alertmanager, and PostgreSQL exporter configuration; verify a smoke request produces correlated metric, trace, and log records without PII.
- [x] 2.6 Add reusable outbox/inbox, idempotency, retry, DLQ, and CloudEvents envelope components without sharing persistence entities; keep replay authorization service-local to platform access and verify unit tests cover duplicate delivery, transaction failure, bounded retries, and replay audit metadata.

## 3. Gateway and platform/access service

- [x] 3.1 Implement gateway JWT validation, issuer and subject principal extraction, routing, rate limiting, correlation IDs, W3C trace propagation, `/api/v1` versioning, health/metrics exclusions, and RFC 9457 errors; the gateway suite verifies malformed, expired, wrong-issuer, and valid signed-token paths through Micronaut HTTP, missing tenant context, pagination bounds, unsupported-version RFC problems, correlation/trace propagation, bounded rate limiting, and health/metrics exclusions.
- [x] 3.2 Implement institution topology, campuses, departments, affiliation relationships, operating/awarding authority, active-state validation, and institution-scoped queries; Testcontainers integration verifies a university with two colleges, invalid relationships, inactive authorities, duplicate commands, pagination, and cross-tenant isolation.
- [x] 3.3 Implement Keycloak principal mapping, memberships, scoped roles, permissions, MFA assurance, and local authorization projections; unit and Testcontainers integration tests verify issuer-plus-subject identity, email non-identity, scoped roles, MFA provenance, projection deduplication, stale-watermark replay, and authorization recovery.
- [x] 3.4 Implement provider global reads and mutations with mandatory reason capture, local authorization decisions, audit emission, and compatible topology/authorization events; implement the bounded `GET /api/v1/admin/audit` search slice with explicit global/institution scope markers and sanitized records. All HTTP privacy operations are explicitly deferred from this executable slice; retain only the versioned privacy schemas for a future durable implementation. Testcontainers and unit tests verify MFA-gated global access, reason enforcement, searchable cross-tenant audit records, and replay audit metadata.
- [x] 3.5 Add topology, identity, authorization, gateway, and contract integration tests plus operator/API documentation; `make check`, `make self-checks`, `make integration-test`, and the authenticated Compose E2E pass. The E2E was verified against commit `16dbfc3` with `COMPOSE_PROJECT_NAME=placement-portal-e2e make stack-e2e` and verifies healthy Compose-managed applications, JWT rejection, idempotency, transactionally paired audit/outbox rows, published Kafka delivery, and topology read/write behavior. This task does not claim runtime telemetry wiring.

## 4. Parallel domain wave: admissions and documents

- [ ] 4.1 Implement application cycles, application validation, lifecycle transitions, verification decisions, offers, acceptance, withdrawal, and institution-scoped authorization; verify all listed states and invalid transitions with problem responses.
- [ ] 4.2 Implement exactly-once enrolment-to-student creation, stable application-to-student linkage, student-enrolled event, and idempotency; verify duplicate commands/events create one student and one business effect.
- [ ] 4.3 Implement document metadata, upload validation, checksum handling, ClamAV quarantine, private MinIO storage, generated-document coordination, and expiring authorized download; verify clean upload, malware quarantine, cross-tenant denial, and storage failure recovery.
- [ ] 4.4 Add admissions and document unit, contract, authorization, outbox/inbox, and end-to-end tests with synthetic fixtures; verify application-to-enrolment and transcript-document references are auditable and contain no PII in events or telemetry.
- [ ] 4.5 Document admissions state transitions, document lifecycle, idempotency keys, and REST/event examples; verify the examples validate against the checked-in contracts.

## 5. Parallel domain wave: academics and attendance

- [ ] 5.1 Implement academic years, terms, programmes, curriculum versions, courses, credits, offerings, sections, faculty assignments, effective states, and institution scope; verify inactive curriculum and cross-institution assignment rejection.
- [ ] 5.2 Implement student course registration with eligibility, curriculum, prerequisite, duplicate, capacity, term, and institution validation; verify valid registration and each invalid-registration scenario.
- [ ] 5.3 Implement teaching sessions, assigned-faculty attendance marking, locking windows, correction requests/approval, thresholds, shortage reports, and versioned history; verify unauthorized marking, locked edit denial, approved correction, and shortage calculation.
- [ ] 5.4 Add academics and attendance metrics, audit events, outbox/inbox handlers, idempotency, recovery behavior, and contract tests; verify duplicate registration/marking produces one state and KPI/notification failure retries safely.
- [ ] 5.5 Document academic setup, registration rules, attendance correction authority, and event ordering; verify the university/college fixture exercises scope and aggregate ordering.

## 6. Parallel domain wave: finance

- [ ] 6.1 Implement fee structures, demands, instalments, concessions, due dates, balances, and institution/academic/student ownership; verify valid demand calculation and invalid concession rejection.
- [ ] 6.2 Implement manual receipts and deterministic local mock payments with pending, succeeded, failed, and reconciled states; verify no real gateway is invoked and failed payments leave balances outstanding.
- [ ] 6.3 Implement idempotent payment commands/callbacks by idempotency key and provider reference, conflict quarantine, durable reconciliation, and bounded retry; verify duplicate success changes a balance once and conflicting callbacks do not mutate it.
- [ ] 6.4 Add finance authorization, audit, collection metrics, trace/log correlation, contract tests, and synthetic payment fixtures; verify cross-institution denial and accounting-projection recovery.
- [ ] 6.5 Document fee and payment state machines, mock adapter semantics, receipt rules, and reconciliation behavior; verify all examples validate and expose no credentials.

## 7. Parallel domain wave: assessment, results, and transcripts

- [ ] 7.1 Implement component-weighted schemes, examinations, marks entry, review, moderation, approval, publication gates, grading, SGPA, and CGPA; verify incomplete/unreviewed/unapproved results cannot publish.
- [ ] 7.2 Implement immutable published result versions and audited correction versions with authority, reason, approval, and dependent recalculation; verify prior publications remain retrievable and unauthorized corrections are denied.
- [ ] 7.3 Implement transcript generation coordination, private document references, authorized expiring downloads, and institution scope; verify cross-tenant access denial and generation retry without duplicate documents.
- [ ] 7.4 Add assessment/result authorization, audit, metrics, traces, event contracts, idempotency, and synthetic end-to-end tests; verify marks-to-publication-to-transcript traceability and no document bytes in events.
- [ ] 7.5 Document result states, grade calculations, correction versions, transcript access, and contract examples; verify published-result scenarios are reproducible from fixtures.

## 8. Parallel domain wave: communications, audit, and analytics

- [ ] 8.1 Implement notice templates, audience resolution, recipient identifiers, institution scope, Mailpit email delivery, local SMS adapter, delivery states, bounded retries, and duplicate suppression; verify successful delivery, adapter failure, and duplicate-event behavior.
- [ ] 8.2 Implement append-only audit ingestion, integrity metadata, access/export search, privacy notices, consent records, retention holds, and data-request states; verify audit mutation denial, duplicate audit deduplication, and required-evidence retention.
- [ ] 8.3 Implement non-PII KPI projections for application conversion, enrolment, registration, attendance shortage, finance, marks, and publication; verify duplicate events, stale KPI status, scope enforcement, and controlled rebuild convergence.
- [ ] 8.4 Add communication, audit, analytics authorization, metrics, traces, DLQ/replay handling, and contract tests; verify Mailpit delivery, audit-storage recovery, KPI freshness alerts, and no PII in projections or telemetry.
- [ ] 8.5 Document notice, audit/privacy, KPI catalogs, freshness behavior, and operator replay procedures; verify documentation points to versioned contracts and required reasons.

## 9. Provider administration

- [ ] 9.1 Implement the admin BFF endpoints for topology, IdP metadata, service health, Kafka/DLQ status, audit search, KPI views, and dashboard links; verify provider and institution scopes are enforced.
- [ ] 9.2 Create the Angular 22/Material workspace under `admin-service`, generate the client from OpenAPI, and implement only provider-control screens with visible institution scope and MFA-sensitive controls; verify no applicant, student, faculty, or academic mutation screen exists.
- [ ] 9.3 Add `/api` development proxy, `includeAdminUi` production build, classpath static resources, safe index fallback, and UI-containing fat-JAR/OCI packaging; verify deep links work while API, health, metrics, and missing assets retain their semantics.
- [ ] 9.4 Add admin UI/API unit, accessibility, authorization, idempotency, contract, and packaging tests; verify a repeated topology command creates one mutation and failed Kafka health is displayed without secrets.
- [ ] 9.5 Document local UI development, generated-client refresh, provider controls, and release packaging; verify `npm ci`, production build, and packaged startup run from documented commands.

## 10. System hardening and delivery

- [ ] 10.1 Implement the end-to-end synthetic journey `application → enrolment → registration → attendance → fee → assessment → result → transcript`; verify one student, one set of business states, correlated audit/metrics/logs/traces, and KPI updates.
- [ ] 10.2 Add failure-recovery tests for Kafka restart, duplicate events, consumer restart, poisoned messages, DLQ replay, object-storage failure, Mailpit failure, payment retry, and stale projections; verify recovery is bounded and never duplicates business state.
- [ ] 10.3 Add security and privacy tests for tenant isolation, MFA, reason enforcement, authorization denial, expiring downloads, secret absence, PII-free events/logs/metrics/traces, and audit immutability; verify all trust-boundary scenarios fail closed.
- [ ] 10.4 Add telemetry verification for Prometheus metrics, searchable Tempo traces, correlated Loki logs, PostgreSQL query metrics without query text, dashboards, alerts, SLO calculations, and seven-day local retention; verify the dedicated telemetry job passes.
- [ ] 10.5 Add GitHub Actions matrices for service JVM/native/OCI builds, admin packaging, integration dependencies, OpenSpec/contract gates, SBOMs, checksums, startup/health verification, and optional GitHub artifact attestations after repository publication; verify every required artifact has evidence.
- [ ] 10.6 Run `make ci` (including its required PostgreSQL/Kafka Testcontainers reliability proof), contract tests, integration tests, and release smoke tests; verify all acceptance scenarios pass and the change is ready for review/archive.

## Workflow follow-up

- Review the completed implementation against every capability spec and acceptance scenario.
- Archive the change only after implementation and verification gates pass.
- After archiving, verify the main specs contain the approved capability requirements and no deferred roadmap item was activated accidentally.

## 11. GDPR/DPDP privacy operations

- [x] 11.1 Add versioned privacy-envelope, privacy-request, consent, erasure-outcome, legal-hold, breach, processing-activity, retention-policy, transfer, and export contracts; add a data inventory mapping every personal-data owner to purpose, jurisdiction, legal basis, notice, retention class, rights hooks, and telemetry exclusions; verify JSON/YAML syntax and every owner has an active policy.
- [x] 11.2 Implement the audit-service privacy authority and policy engine for verified self-service requests, super-admin approval, access/portability artifacts, permitted-field rectification, restriction/objection, consent withdrawal, policy-driven erasure/anonymization, immutable tombstones, holds, request status, and idempotency; verify the executable privacy self-check covers duplicate commands and fail-closed missing-policy behavior.
- [x] 11.3 Add cross-service privacy propagation and retention-worker contracts/hooks for admissions, academics, attendance, finance, assessment, communications, documents, analytics, identity, and API access; verify each workflow requires the privacy envelope, propagates restriction/consent/erasure outcomes, and emits no prohibited PII in telemetry.
- [ ] 11.4 Add the future self-service privacy-request and admin control-plane HTTP operations for verification, approval/rejection, rectification, restriction, erasure/anonymization, portability, consent, holds, policy/notice/retention/transfer/DPIA/breach management, and status responses. These operations are contract-only until a durable privacy runtime exists; the executable OpenAPI advertises none of them. Retain the versioned JSON/CSV export-artifact schema as future-facing. Verify cross-institution requests fail closed and admin mutations require MFA, reason, and audit correlation when this future runtime is implemented.
- [x] 11.5 Add India-default and separately deployed EU installation metadata, transfer safeguards, subprocessor register, and no-silent-replication checks; verify an India/EU cross-installation operation is denied unless an explicit non-expired transfer record is approved and audited.
- [x] 11.6 Add synthetic end-to-end GDPR/DPDP contract and privacy self-checks for access, rectification, erasure, holds, restriction, objection, consent withdrawal, breach evidence, duplicate retries, retention, transfer controls, and PII-free telemetry; verify the privacy checks and all existing contract/build gates pass in CI.
