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

## CI/CD — Distroless OCI, GHCR, SLSA Provenance & Security

### Container Runtime Contract (breaking change since v2.1.0)

All 11 application services and 10 migration services run on shell-less
Distroless images. There is no `/bin/sh`, no package manager, and no interactive
shell inside any production image.

**JVM application images** (`gcr.io/distroless/java-base-debian12:nonroot` + `jlink`):

- User: `65532:65532` (nonroot — not `10001:10001`, which is rejected by CI)
- Entrypoint: exec-form `["/opt/java/bin/java", "@/app/main-class"]` (no shell wrapper)
- Healthcheck: exec-form `["/opt/java/bin/java", "-cp", "/app/lib/*", "com.subhrodip.placementportal.health.Healthcheck"]`
- The healthcheck jar (`app/lib/healthcheck-*.jar`) is bundled in every application image via `:libs:healthcheck`
- `app/main-class` contains the `-cp /app/lib/* <MainClass>` arguments file read by `@`-syntax
- `ENV JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp` is set on every JVM image

**Native Distroless images** (`gcr.io/distroless/cc-debian12:nonroot`):

- User: `65532:65532`
- Entrypoint: exec-form `["/app/service"]`
- Healthcheck: exec-form `["/app/service", "--healthcheck"]`
- No JRE, no `/opt/java`, no shell

**Migration images** share the JVM Distroless base; entrypoint is
`["/opt/java/bin/java", "-cp", "/app/migration-lib/*:/app/lib/*", "com.subhrodip.placementportal.migration.MigrationRunner"]`.

### GHCR Publishing — Native Images Only

Only **native Distroless images** are published to GHCR. JVM images are built
and verified as GitHub Actions run artifacts and are never pushed to a registry.

| Event | Tag(s) written |
|-------|----------------|
| Push to `master` | `ghcr.io/ohbus/placement-portal-<service>:sha-<12-hex>`, `:qa` |
| Release published | `:vX.Y.Z`, `:vX.Y`, `:latest` (digest promotion — no rebuild) |
| Pull request | No GHCR push; images verified as run artifacts only |

Multi-arch indexes (`linux/amd64` + `linux/arm64`) are assembled via
`docker buildx imagetools create` from per-arch digests produced by the
`native-distroless-oci` matrix job. Images are **never rebuilt** at promotion
time — only the manifest index is retargeted.

### Verifying SLSA Provenance Attestations

```bash
# Verify a native image attestation (requires gh CLI with repo scope)
gh attestation verify oci://ghcr.io/ohbus/placement-portal-gateway-service:sha-<SHORT_SHA> \
  --owner ohbus

# Verify all 11 services at a release tag
for svc in gateway-service platform-access-service admissions-student-service \
    academics-attendance-service finance-service assessment-result-service \
    communication-service document-service audit-service analytics-service admin-service; do
  gh attestation verify oci://ghcr.io/ohbus/placement-portal-${svc}:v1.0.0 --owner ohbus
done
```

Provenance is attached by `actions/attest-build-provenance@v4` during
`ci-branch.yml` and `release-promote.yml`. Fork PRs skip attestation
(`enable_attestations: false`) because they cannot access the `id-token`.

### CycloneDX SBOMs

SBOMs are generated by `org.cyclonedx.bom` (v2.3.0) during every build:

```bash
# Generate locally
./gradlew cyclonedxBom --no-daemon
# Output: build/reports/cyclonedx/bom.json and bom.xml
```

CI uploads SBOMs as workflow run artifacts (`cyclonedx-sbom-*`) and attaches
them to GitHub Releases as `sbom-bundle-<tag>.zip` via `gh release upload`.
Trivy also scans each OCI image and the filesystem for CVEs, uploading SARIF to
GitHub Code Scanning.

### SonarCloud

Project key: `ohbus_placement-portal-backend`, organization: `ohbus`.

For **branch pushes** (`master`), Sonar runs directly in `gradle-build-sbom-sonar`
with `SONAR_TOKEN` from the repository secret.

For **fork PRs**, the `sonar-fork.yml` workflow runs on `workflow_run` completion
(trusted base context), downloads the `sonar-fork-artifacts` archive produced
by the PR's `gradle-build-sbom-sonar` job, validates it for path traversal and
special files, and runs `sonar-scanner` CLI without executing any fork code.

For **non-fork PRs**, Sonar runs inline in the reusable workflow when
`run_sonar: true`.

### Dependabot

Automated dependency updates are configured in `.github/dependabot.yml` across
all five ecosystems: Gradle (`/` and `/build-logic`), GitHub Actions (`/`),
`uv`/pip (`/tools`), npm (`/services/admin-service/frontend`), and Docker
(`/infra/docker`, `/infra/compose`). Updates run weekly.

### GitHub Environments (`qa`, `production`)

The `deploy-qa` job in `ci-branch.yml` and `deploy-production` job in
`release-promote.yml` are gated on repository variables. They fail closed
when the variables are unset:

```bash
# Fail-closed guard (already in the workflow):
# deploy-qa:   if: vars.QA_DEPLOY_ENABLED == 'true'
# deploy-prod: if: vars.PROD_DEPLOY_ENABLED == 'true'
```

**Required repository variables** (Settings → Secrets and variables → Actions → Variables):

| Variable | Environment | Purpose |
|----------|-------------|---------|
| `QA_DEPLOY_ENABLED` | `qa` | Set `true` to activate QA deploys |
| `QA_DEPLOY_TARGET` | `qa` | Deploy target (host / cluster endpoint) |
| `PROD_DEPLOY_ENABLED` | `production` | Set `true` to activate production deploys |
| `PROD_DEPLOY_TARGET` | `production` | Deploy target |

**Required repository secrets** (Settings → Secrets and variables → Actions → Secrets):

| Secret | Environment |
|--------|-------------|
| `QA_DEPLOY_CREDENTIALS` | `qa` |
| `PROD_DEPLOY_CREDENTIALS` | `production` |
| `SONAR_TOKEN` | (repository-level) |
| `GHCR_TOKEN` | (repository-level) |

**Provisioning environments via GitHub API** (requires a token with
`administration:write` on the repository — a classic PAT or fine-grained token
with "Environments" write permission):

```bash
# Create qa environment (no required reviewers)
curl -X PUT \
  -H "Authorization: Bearer <ADMIN_TOKEN>" \
  -H "Accept: application/vnd.github+json" \
  https://api.github.com/repos/ohbus/placement-portal-backend/environments/qa \
  -d '{"wait_timer":0}'

# Create production environment with required reviewers
curl -X PUT \
  -H "Authorization: Bearer <ADMIN_TOKEN>" \
  -H "Accept: application/vnd.github+json" \
  https://api.github.com/repos/ohbus/placement-portal-backend/environments/production \
  -d '{
    "wait_timer": 0,
    "reviewers": [{"type": "User", "id": <YOUR_GITHUB_USER_ID>}],
    "deployment_branch_policy": {"protected_branches": false, "custom_branch_policies": true}
  }'
```

Alternatively, create them in the GitHub UI:
**Settings → Environments → New environment** → name `qa` or `production`,
add required reviewers for `production`, and add the variables/secrets above.

The `ci-branch.yml` and `release-promote.yml` workflows will pass through
deploy jobs silently (skipped) until `QA_DEPLOY_ENABLED` / `PROD_DEPLOY_ENABLED`
are set to `true`.
