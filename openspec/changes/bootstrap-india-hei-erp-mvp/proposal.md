# Proposal

## Why

Standalone universities, autonomous colleges, and affiliated-college networks need one India-focused academic system that can carry a learner from application through transcript publication while preserving institution boundaries, auditable authority, and reliable integrations. This greenfield MVP establishes that end-to-end contract now, with local deterministic adapters and production-shaped operational controls so later frontends and external integrations do not require a redesign.

## What Changes

- Define a Java 25/Kotlin/Micronaut Gradle monorepo with coarse-grained services for gateway, platform access, admissions and students, academics and attendance, finance, assessment and results, communications, documents, audit, analytics, and provider administration.
- Use the organization Gradle group `com.subhrodip` and the Java base namespace `com.subhrodip.placementportal` for every service, test, and generated entry point; keep service-owned authorization and replay logic local to its owning service.
- Add institution topology, identity mapping, scoped authorization, provider super-admin controls, versioned REST APIs, RFC 9457 errors, pagination, idempotency, and tenant isolation.
- Add a governed error taxonomy under `contracts/errors` with stable six-digit codes, catalog-backed RFC 9457 problems, bounded diagnostics, redaction, privacy-safe telemetry, and explicit retry/disclosure policies. All implementation packages and generated entry points remain under `com.subhrodip` and `com.subhrodip.placementportal`.
- Define the first executable topology slice through flat `/api/v1/topology/campuses`, `/api/v1/topology/departments`, and `/api/v1/topology/relationships` commands and queries, with institution scope, pagination, idempotency, audit, and versioned events.
- Specify the academic lifecycle: admissions, enrolment, student registry, programmes, curricula, courses, offerings, registration, attendance, fees, examinations, marks, results, grades, transcripts, notices, and private documents.
- Define CloudEvents over Apache Kafka 4.4 with AsyncAPI/JSON Schema contracts, transactional outbox, inbox deduplication, bounded retries, DLQs, replay, and compatibility rules.
- Define Docker-only local delivery in a fast core mode (all application services plus PostgreSQL, Kafka, Keycloak, MinIO, Mailpit, and ClamAV) and a full verification mode that adds Prometheus, Grafana, Tempo, Loki, Alloy, Alertmanager, and PostgreSQL exporter with mandatory telemetry smoke proof.
- Package a provider-only Angular 22/Material control-plane SPA in the admin service, including production build, static-resource serving, generated API client, and fat-JAR/OCI release behavior.
- Add audit, privacy, consent, retention, access/export tracking, non-PII KPI projections, SLOs, telemetry verification, per-module JaCoCo gates, CI gates, SBOMs, checksums, and future artifact attestation hooks.
- Extend the privacy authority with durable self-service and administrator HTTP operations for GDPR and India DPDP subject rights, policy-driven erasure/anonymization, legal holds, processing records, breach evidence, transfer controls, expiring exports, and privacy-safe propagation across every personal-data workflow.
- Explicitly defer library, online exams, placements, alumni, assets, health cards, identity cards, HR/payroll, hostel, transport, research, accreditation, scholarships, grievance, convocation, affiliation governance workflows, and live ABC/NAD/APAAR integrations.

## Capabilities

### New Capabilities

- `platform/institution-topology`: institution, campus, department, affiliation, awarding authority, and organizational scope.
- `platform/identity-and-authorization`: Keycloak principal mapping, memberships, scoped roles, MFA requirements, and authorization projections.
- `platform/api-access`: gateway ingress, REST versioning, validation errors, pagination, idempotency, correlation, and institution resolution.
- `platform/error-contract-and-reporting`: cataloged problem identities, safe boundary translation, redaction, retry classification, and privacy-safe error telemetry shared by gateway and platform access.
- `platform/provider-control-plane`: provider administration APIs and the bundled Angular control-plane SPA.
- `student-lifecycle/admissions-and-registration`: application cycles, applications, verification, offers, enrolment, student identity, and lifecycle states.
- `academics/programmes-courses-and-registration`: academic structure, curricula, offerings, faculty assignments, and course registration.
- `academics/attendance`: teaching sessions, marking, locking, correction windows, thresholds, and shortage reporting.
- `finance/fees-and-payments`: fee structures, demands, instalments, concessions, local payments, receipts, and reconciliation.
- `assessment/examinations-results-and-transcripts`: assessment schemes, examinations, marks, approval, publication, grading, SGPA/CGPA, and transcripts.
- `communications/notices-and-delivery`: notices, audiences, templates, email through Mailpit, local SMS, retries, and delivery status.
- `platform/document-management`: private MinIO documents, validation, quarantine, checksums, generated documents, and authorized downloads.
- `platform/audit-and-compliance`: append-only audit, access/export logging, privacy notices, consent, retention, and data requests.
- `platform/event-contracts-and-reliability`: Kafka event envelope, outbox/inbox, delivery semantics, retries, DLQs, replay, and schema compatibility.
- `platform/analytics-and-kpis`: non-PII projections and provider/institution KPI queries.
- `platform/observability-and-slos`: metrics, logs, traces, database monitoring, dashboards, alerting, and telemetry verification.
- `platform/local-development-and-delivery`: pinned local services, build artifacts, CI, SBOMs, checksums, and release verification.

### Modified Capabilities

`platform/audit-and-compliance` is expanded from basic audit/privacy records into the privacy operations authority for GDPR and India DPDP rights, policy, retention, breach, and transfer workflows.

## Impact

- Adds all OpenSpec requirements, architecture decisions, interface contracts, acceptance scenarios, and implementation work packages under this change.
- Establishes executable public REST contracts for every in-scope command, including admissions and durable privacy operations, plus AsyncAPI, typed JSON Schema, event, authorization, audit, KPI, and SLO contracts for the services and admin SPA.
- Introduces pinned platform baselines: Java 25, Kotlin 2.4.21, Gradle 9.9.1, Micronaut Platform 5.2.7, Angular 22/Material, Apache Kafka 4.4, and the specified local infrastructure.
- Requires separate service databases, migration-owner and restricted runtime roles, one-shot Docker migration services, Keycloak realm configuration, Kafka topics, MinIO buckets, observability configuration, CI workflows, reproducible local OCI images, and packaged-startup verification.
- Requires every implementation unit to advance in order from OpenSpec requirement to machine contract, code, tests, documentation, verification evidence, and only then its task checkbox.
- The repository is the implementation home as well as the planning home: backend source, contracts, infrastructure, tests, documentation, and this OpenSpec change will evolve together.
- No existing production API, data, external credential, remote repository, cloud deployment, or production legal certification is migrated by this change.
