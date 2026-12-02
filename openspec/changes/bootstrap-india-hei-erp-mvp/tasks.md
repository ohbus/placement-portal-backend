# Tasks

Implementation namespace: all Gradle modules use group `com.subhrodip`, and
all Java implementation and test packages use
`com.subhrodip.placementportal.<service>`.
All referenced JVM packages and types use imports; fully qualified names are
allowed only in package and import declarations and are checked by `make imports`.

Every implementation unit is completed in this order: OpenSpec specification,
machine contract, code, tests, documentation, verification evidence, then task
checkbox. A checkbox is not complete until its stated evidence exists.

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
- [x] 2.5 Add the checked-in Micrometer, OpenTelemetry OTLP, structured logging, W3C HTTP/Kafka propagation, Prometheus scraping, Alloy-to-Loki/Tempo forwarding, Grafana datasource/dashboard, Alertmanager, and PostgreSQL exporter configuration. This configuration task makes no runtime telemetry claim; task 2.8 owns the real smoke proof.
- [x] 2.6 Add reusable outbox/inbox, idempotency, retry, DLQ, and CloudEvents envelope components without sharing persistence entities; keep replay authorization service-local to platform access and verify unit tests cover duplicate delivery, transaction failure, bounded retries, and replay audit metadata.
- [x] 2.7 Add JaCoCo HTML/XML reporting and threshold summaries to every executable Gradle module; block `make check` and CI below 95% line or 90% branch coverage per module, require 100% branch coverage in every source-bearing module containing authorization, MFA, tenant isolation, privacy, error mapping, idempotency, retry, or mutation-decision logic, and exclude only generated code and unavoidable framework bootstrap.
- [x] 2.8 Wire real Prometheus endpoints, OTLP traces, W3C HTTP/Kafka propagation, structured JSON correlation/redaction, separate liveness/readiness, and readiness checks for database, migrations, Kafka, and identity; verify in the full Compose profile that Prometheus, Tempo, Loki, Alloy, dashboards, alerts, and seven-day retention expose one correlated smoke request without PII, secrets, SQL text, or raw exceptions while health/metrics remain outside business authorization and rate-limit accounting. Verified by the authenticated Compose E2E/Kafka correlation assertion and full telemetry smoke (Prometheus, Tempo, Loki, Alloy, Grafana, Alertmanager, retention, payload privacy) with the same correlation ID; gateway tests cover health/metrics authorization and rate-limit exclusions.
- [x] 2.9 Run migrations through dedicated one-shot Docker services with separate migration-owner and runtime roles; prevent runtime schema changes, audit-trigger disablement, and audit-protection mutation; namespace idempotency by operation, scope, institution/global scope, and key; verify existing-data migration, duplicate retry, audit immutability, and independent tenants reusing the same key. Verified by clean Compose migration services and `verify-migration-boundaries.sh` (runtime ALTER/trigger denial, role/ownership/CREATE boundaries), Flyway legacy-row preservation integration coverage, namespaced duplicate/concurrent/independent-tenant idempotency coverage, and append-only audit mutation tests.
- [x] 2.10 Provide explicit core and full-verification Compose modes. Core includes every implemented application service plus PostgreSQL, Kafka, Keycloak, MinIO, Mailpit, and ClamAV; full adds Prometheus, Grafana, Tempo, Loki, Alloy, Alertmanager, and PostgreSQL exporter. Build each application from a multi-stage Dockerfile into a pinned minimal Java runtime image with a non-root user, read-only-compatible filesystem, explicit health check, no committed secrets, private networks, named volumes, service-owned databases, and dependency health gates; verify both isolated modes build from a clean checkout without a host application runtime. Verified by clean-checkout full rebuild/startup/E2E/telemetry proof (`placement-portal-full-clean-20261202`) and core image rebuild plus serialized core Docker startup/runtime/E2E proof (`placement-portal-core-clean-20261202`); `docker-runtime-evidence` checks non-root/read-only/capability/health/JAVA_TOOL_OPTIONS constraints, while package-smoke is limited to checksum/SBOM artifact evidence.

## 3. Gateway and platform/access service

- [x] 3.1 Implement gateway JWT validation, issuer and subject principal extraction, routing, rate limiting, correlation IDs, W3C trace propagation, `/api/v1` versioning, health authorization/rate-limit exclusions, metrics rate-limit exclusion, and RFC 9457 errors; the gateway suite verifies malformed, expired, wrong-issuer, and valid signed-token paths through Micronaut HTTP, missing tenant context, pagination bounds, unsupported-version RFC problems, correlation/trace propagation, bounded rate limiting, health authorization/rate-limit exclusion, and metrics rate-limit exclusion. Task 2.8 owns metrics authorization exclusion.
- [x] 3.2 Implement institution topology, campuses, departments, affiliation relationships, operating/awarding authority, active-state validation, and institution-scoped queries; Testcontainers integration verifies a university with two colleges, invalid relationships, inactive authorities, duplicate commands, pagination, and cross-tenant isolation.
- [x] 3.3 Implement Keycloak principal mapping, memberships, scoped roles, permissions, MFA assurance, and local authorization projections; unit and Testcontainers integration tests verify issuer-plus-subject identity, email non-identity, scoped roles, MFA provenance, projection deduplication, stale-watermark replay, and authorization recovery.
- [x] 3.4 Implement provider global reads and mutations with mandatory reason capture, local authorization decisions, audit emission, and compatible topology/authorization events; implement the bounded `GET /api/v1/admin/audit` search slice with explicit global/institution scope markers and sanitized records. All HTTP privacy operations are explicitly deferred from this executable slice; retain only the versioned privacy schemas for a future durable implementation. Testcontainers and unit tests verify MFA-gated global access, reason enforcement, searchable cross-tenant audit records, and replay audit metadata.
- [x] 3.5 Add topology, identity, authorization, gateway, and contract integration tests plus operator/API documentation; `make check`, `make self-checks`, `make integration-test`, and the authenticated Compose E2E pass. The E2E was verified against commit `16dbfc3` with `COMPOSE_PROJECT_NAME=placement-portal-e2e make stack-e2e` and verifies healthy Compose-managed applications, JWT rejection, idempotency, transactionally paired audit/outbox rows, published Kafka delivery, and topology read/write behavior. This task does not claim runtime telemetry wiring.

## 4. Parallel domain wave: admissions and documents

- [ ] 4.1 Promote the admissions REST commands to executable OpenAPI and add typed application command/response and `student.application.submitted` schemas; implement application cycles, validation, lifecycle transitions through accepted or withdrawn, verification decisions, missing-information handling, offers, and institution-scoped authorization; verify every state and invalid transition through executable problem responses.
- [ ] 4.2 Implement enrolment, exactly-once student creation, stable application-to-student linkage, the `student.enrolled` event, and idempotency; verify duplicate commands/events create one student, one linkage, one event, and one business effect.
- [ ] 4.3 Implement document metadata, upload validation, checksum handling, ClamAV quarantine, private MinIO storage, generated-document coordination, and expiring authorized download; verify clean upload, malware quarantine, cross-tenant denial, and storage failure recovery.
- [ ] 4.4 Add admissions and document unit, contract, authorization, outbox/inbox, and end-to-end tests with synthetic fixtures; verify application-to-enrolment and transcript-document references are auditable and contain no PII in events or telemetry.
- [x] 4.5 Document admissions state transitions, document lifecycle, idempotency keys, and REST/event examples; verify the examples validate against the checked-in contracts. `make contracts` validates the synthetic REST examples against OpenAPI request schemas and the event examples against versioned JSON schemas.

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

- [ ] 9.1 Implement the admin BFF endpoints for topology, IdP metadata, service health, Kafka/DLQ status, authorized replay, audit search, KPI views, and dashboard links. Promote replay into the executable OpenAPI and ownership contracts and implement provider authorization, recent MFA, reason, idempotency, audit correlation, and fail-closed dependencies; verify provider and institution scopes are enforced.
- [ ] 9.2 Create the Angular 22/Material workspace under `admin-service`, generate the client from OpenAPI, and implement only provider-control screens with visible institution scope and MFA-sensitive controls; verify no applicant, student, faculty, or academic mutation screen exists.
- [x] 9.3 Add `/api` development proxy, `includeAdminUi` production build, classpath static resources, safe index fallback, and UI-containing fat-JAR/OCI packaging; verify deep links work while API, health, metrics, and missing assets retain their semantics. Verified by `proxy.conf.json`, `-PincludeAdminUi=true` packaging, anonymous root/deep-link/health checks, bundled hashed JS/CSS asset checks, and 404 missing-asset behavior in `HealthHttpTest` and packaged startup.
- [ ] 9.4 Add admin UI/API unit, accessibility, authorization, idempotency, contract, and packaging tests; verify a repeated topology command creates one mutation and failed Kafka health is displayed without secrets.
- [x] 9.5 Document local UI development, generated-client refresh, provider controls, and release packaging; verify `npm ci`, production build, and packaged startup run from documented commands. Verified by `services/admin-service/README.md`, `npm ci --ignore-scripts --legacy-peer-deps`, `npm run build`, `installDist -PincludeAdminUi=true`, and Java 25 packaged startup with health, root, deep-link, and bundled-asset checks.

## 10. System hardening and delivery

- [ ] 10.1 Implement the end-to-end synthetic journey `application → enrolment → registration → attendance → fee → assessment → result → transcript`; verify one student, one set of business states, correlated audit/metrics/logs/traces, and KPI updates.
- [ ] 10.2 Add failure-recovery tests for Kafka and consumer restart, duplicate commands/events, poisoned messages and authorized DLQ replay, database, object-storage, ClamAV, Mailpit, and local-payment failures, plus stale projections; verify recovery is bounded and never duplicates business state.
- [ ] 10.3 Add security and privacy tests for tenant isolation, MFA, missing reason, inactive authority, authorization denial, expired downloads, runtime-role audit immutability, secret absence, and PII/document-byte/SQL-text/raw-exception-free events and telemetry; verify every trust-boundary scenario fails closed.
- [ ] 10.4 Add telemetry verification for Prometheus metrics, searchable Tempo traces, correlated Loki logs, PostgreSQL query metrics without query text, dashboards, alerts, SLO calculations, and seven-day local retention; verify the dedicated telemetry job passes.
- [ ] 10.5 Add GitHub Actions matrices for service JVM/native/OCI builds, admin packaging, integration dependencies, OpenSpec/contract gates, coverage verification, SBOMs, checksums, and packaged startup/readiness verification; verify every local artifact has reproducible evidence without registry publication or production attestations.
- [ ] 10.6 Add the canonical isolated full-verification flow that rebuilds images, starts the stack under an explicit Compose project name, runs one-shot migrations, waits for readiness, executes authenticated end-to-end journeys and telemetry correlation assertions, and tears down only its own project and volumes; verify `make check`, `make ci`, full Docker E2E, full telemetry E2E, coverage verification, and package smoke tests pass from a clean checkout using Docker only.
- [ ] 10.7 Perform the final reproducibility audit: verify every in-scope task has its stated evidence, no executable endpoint remains future-only, all documentation/contracts/code/fixtures/task states agree, all application images are reproducible, the complete local stack rebuilds and runs using Docker only, and `git status --porcelain` is empty after generation, tests, and packaging.

## Workflow follow-up

- Review the completed implementation against every capability spec and acceptance scenario.
- Archive the change only after implementation and verification gates pass.
- After archiving, verify the main specs contain the approved capability requirements and no deferred roadmap item was activated accidentally.

## 11. GDPR/DPDP privacy operations

- [x] 11.1 Add versioned privacy-envelope, privacy-request, consent, erasure-outcome, legal-hold, breach, processing-activity, retention-policy, transfer, and export contracts; add a data inventory mapping every personal-data owner to purpose, jurisdiction, legal basis, notice, retention class, rights hooks, and telemetry exclusions; verify JSON/YAML syntax and every owner has an active policy.
- [x] 11.2 Implement the audit-service privacy authority and policy engine for verified self-service requests, super-admin approval, access/portability artifacts, permitted-field rectification, restriction/objection, consent withdrawal, policy-driven erasure/anonymization, immutable tombstones, holds, request status, and idempotency; verify the executable privacy self-check covers duplicate commands and fail-closed missing-policy behavior.
- [x] 11.3 Add cross-service privacy propagation and retention-worker contracts/hooks for admissions, academics, attendance, finance, assessment, communications, documents, analytics, identity, and API access; verify each workflow requires the privacy envelope, propagates restriction/consent/erasure outcomes, and emits no prohibited PII in telemetry.
- [ ] 11.4 Promote and implement durable self-service privacy-request and admin control-plane HTTP operations for verification, approval/rejection, access, portability, rectification, restriction/objection, erasure/anonymization, consent, holds, policy/notice/retention/transfer/DPIA/breach management, export artifacts, and status responses. Keep every operation institution-scoped, idempotent, audited, and fail closed; verify cross-institution denial, duplicate retries, durable restart recovery, verified self-service identity, and MFA/reason/audit-correlation enforcement for admin mutations.
- [x] 11.5 Add India-default and separately deployed EU installation metadata, transfer safeguards, subprocessor register, and no-silent-replication checks; verify an India/EU cross-installation operation is denied unless an explicit non-expired transfer record is approved and audited.
- [x] 11.6 Add synthetic end-to-end GDPR/DPDP contract and privacy self-checks for access, rectification, erasure, holds, restriction, objection, consent withdrawal, breach evidence, duplicate retries, retention, transfer controls, and PII-free telemetry; verify the privacy checks and all existing contract/build gates pass in CI.
