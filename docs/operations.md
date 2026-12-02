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
admissions, academics, finance, assessment, and document containers. It verifies
HTTP 401 on actual protected domain routes, then uses a token from the local
realm to create synthetic topology through the gateway. It retries one command
with the same idempotency key, checks for one idempotency record, one outbox
record, and one audit record with the requested correlation and trace context,
and verifies that Kafka receives the `topology.campus.v1` event.

The ordered student lifecycle has service-owned integration evidence in
`contracts/fixtures/synthetic-journey.json`. Its authenticated Compose journey
requires trusted Keycloak token validation in each domain service and local
synthetic identities with institution scope, fresh authorization, and authority
for finance and assessment operations. Self-service submissions also require a
verified applicant identity. The local provider fixture supplies the topology
privileges. Proving automatic KPI updates requires a runtime path from business
events to the analytics projection.

`make package-smoke` builds JVM artifacts and writes SHA-256 checksums plus a
CycloneDX SBOM under `build/package-evidence/`. The SBOM lists actual Gradle
runtime artifacts with resolved versions, Maven package URLs, and artifact
hashes; it does not infer versions from a printed dependency tree. CI builds
each of the eleven application images and nine migration images separately,
without publishing images or requiring registry credentials.

`make recovery-evidence` runs every named synthetic failure/recovery test in
`contracts/fixtures/recovery-evidence.json` with Testcontainers enabled. It
fails closed when Docker-backed evidence is not explicitly enabled and groups
tests by service so duplicate business-state and bounded-retry assertions are
executed rather than merely catalogued.
