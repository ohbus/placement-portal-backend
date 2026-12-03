# Operations Guide

Local infrastructure belongs under `infra/` and is documented by its directory README. The target local stack includes PostgreSQL, Apache Kafka 4.4 in KRaft mode, Keycloak, MinIO, Mailpit, ClamAV, Prometheus, Grafana, Tempo, Loki, Alloy, Alertmanager, and PostgreSQL exporter.

Services must expose health, Prometheus metrics, structured JSON logs, and OpenTelemetry traces with W3C propagation. Telemetry excludes PII, document contents, and query text. Failure handling uses durable outbox/inbox records, bounded retries, DLQs, and audited replay.

Use synthetic data only. Do not commit local credentials or dependency state.

Use the Makefile for local operations:

```text
make infra-up
make infra-up-telemetry
make infra-health
make infra-logs
make infra-down
make stack-up
make stack-health
make stack-e2e
make stack-logs
make stack-down
make recovery-evidence
```

The core target changes local Docker state. The telemetry profile is opt-in;
all long-running services are healthchecked, dependencies are health-gated, and
`make infra-health` checks healthy core/telemetry containers plus successful
completion of the Kafka and MinIO initializers.
`make infra-down` does not remove named volumes.

The application profile builds and runs all application services, including
`gateway-service` on port 8080 and `platform-access-service` on port 8081. The
imported local Keycloak realm contains the synthetic `provider-admin` user with
the example-only password. Replace the password before shared environment use.
Its password-backed
`mfa_assurance=MFA_RECENT` claim is explicitly synthetic-test-only and is not
production MFA evidence. Production deployments must set
`MFA_ASSURANCE_SOURCE=authenticator-backed` and issue the matching claim only
after an authenticator-backed MFA ceremony. Fresh PostgreSQL volumes create the
separate `platform_access` database and apply its Flyway migrations.

`make stack-e2e` requires healthy Compose-owned gateway, platform-access,
admissions, academics, finance, assessment, document, and analytics containers.
It verifies HTTP 401 on protected domain routes and uses the local realm's synthetic
identity to run the application-to-transcript lifecycle against the domain
services. Read-only queries check one record for each stage, tied to the same
student and institution, with the expected states. The checks also verify
enrolment, registration, and attendance audit correlation and the recorded
correlation and trace context of enrolment, result, and transcript events.

The lifecycle smoke verifies application, enrolment, and published-result events
through the authenticated analytics projection path. The analytics service now
consumes the versioned Kafka topics directly and the smoke also performs a
duplicate-safe authenticated HTTP ingress check; it verifies each institution
KPI increases at most once, reports `FRESH`, and refers to the source event
persisted with the journey correlation ID. HTTP ingress remains the deterministic
operator/recovery path while Kafka is the normal projection path.

The same lifecycle smoke retries the enrolment and attendance commands with
their original idempotency keys, then restarts the analytics consumer and checks
that the KPI value and source event identity remain unchanged and fresh. This is
the local duplicate-delivery and consumer-restart recovery evidence; the broader
database, storage, ClamAV, Mailpit, and local-payment failure matrix remains
covered by `make recovery-evidence`.

The same `make stack-e2e` flow also exercises the durable privacy HTTP boundary:
it creates an institution-scoped active policy through the provider control plane,
obtains a verified synthetic `privacy-subject` token, verifies the subject,
creates and retries an access request, approves it with recent MFA and a reason,
creates and retries a JSON export, and downloads the private MinIO artifact with
the subject's expiry-bound capability. The smoke asserts HTTP 201/200 responses,
stable request and artifact IDs on retries, and a non-empty 292-byte download;
the export and download remain correlated and audited without exposing payload
bytes in telemetry.

The topology journey creates records through the gateway, retries one command
with the same idempotency key, checks the corresponding idempotency, outbox, and
audit records, and verifies that Kafka receives `topology.campus.v1`. The rebuilt
full-verification telemetry smoke checks gateway traces and logs for the shared
correlation ID, Prometheus metrics, redaction, and service identity; the same
correlation is also persisted in the lifecycle audit and event records.

`make package-smoke` builds JVM artifacts and writes SHA-256 checksums plus a
CycloneDX SBOM under `build/package-evidence/`. The SBOM lists actual Gradle
runtime artifacts with resolved versions, Maven package URLs, and artifact
hashes; it does not infer versions from a printed dependency tree. CI builds
each of the eleven application images and nine migration images separately,
without publishing images or requiring registry credentials. Each OCI matrix
entry also verifies its non-root runtime metadata, service entrypoint, packaged
executable, and application healthcheck (or migration runner) before the image
is accepted.

Native delivery uses the same shared Graal convention. Project-owned
`META-INF/native-image` metadata is explicitly supplied to Graal during each
native build; commit `ae4c391` verified gateway and audit-service executable
artifacts and Micronaut startup locally, `41b627a` verified analytics
executable generation and `ServerStartupEvent` without a reflection failure,
the extended admissions, finance, platform-access, and communication-service
probes verified executable generation plus Micronaut startup without reflection
failures; document-service also produced a native executable and reached
Micronaut startup on port 19403 without reflection failure. Assessment native
compilation with `ResultView` and `TranscriptView` metadata reached Micronaut
startup on port 19613; academics native compilation reached Micronaut startup on
port 22003 without reflection failure. CI serializes matching amd64/arm64 native runners,
builds architecture-tagged native OCI images, verifies executable/image
architecture, and health-checks each container with guaranteed cleanup. The
workflow passes `actionlint .github/workflows/ci.yml` for its serialized
amd64/arm64 matrix. Admin-service also reached Micronaut startup on port 22103
without reflection failure. Native OCI packaging and readiness evidence for all
services remains a separate CI requirement, including hosted execution proof.

`make recovery-evidence` runs every named synthetic failure/recovery test in
`contracts/fixtures/recovery-evidence.json` with Testcontainers enabled. It
fails closed when Docker-backed evidence is not explicitly enabled and groups
tests by service so duplicate business-state and bounded-retry assertions are
executed rather than merely catalogued.
