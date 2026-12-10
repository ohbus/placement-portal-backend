# platform/local-development-and-delivery Specification

## Purpose
Defines the locked Python repository tooling environment, verification gates, delivery lifecycle isolation, and container initialization behavior for local development and CI.

## Requirements

### Requirement: Repository verification uses a locked Python environment

Host-side Python tooling SHALL use a checked-in dependency lock and a declared interpreter version. Verification SHALL fail if the environment cannot be prepared from the lock. Python project files and generated environment state SHALL live under the repository tooling directory.

#### Scenario: Run from a clean checkout

- **WHEN** a contributor or CI job invokes the documented Make verification target with the supported toolchain
- **THEN** it uses the locked tooling environment without writing project metadata or a virtual environment at the repository root

#### Scenario: Lock is stale

- **WHEN** tooling metadata changes without its corresponding lock update
- **THEN** verification fails before running the affected check

### Requirement: Migrated tooling preserves verification and initialization behavior

The migration SHALL preserve supported entry points, failure handling, synthetic evidence, and scoped resource ownership. Required validation and dependencies SHALL fail closed. Local stack initialization SHALL preserve dependency readiness, existing-volume behavior, and service isolation.

#### Scenario: Required evidence is missing

- **WHEN** a migrated gate receives invalid configuration or cannot establish required evidence
- **THEN** it exits unsuccessfully with actionable diagnostics and never reports a successful gate

#### Scenario: Verification owns an isolated stack

- **WHEN** full verification completes, fails, or is interrupted
- **THEN** it retains the required evidence and cleans up only resources owned by its invocation under the existing cleanup rules

#### Scenario: Project name is already in use

- **WHEN** a lifecycle-owning verification run requests an existing project name or a name another verification run has claimed
- **THEN** the new invocation fails before touching that project or its volumes

#### Scenario: Initialize and restart local dependencies

- **WHEN** Compose initializes a fresh stack and then restarts it against its existing volumes
- **THEN** the expected databases, topics, buckets, and access controls are present without resetting existing data

### Requirement: JVM and migration containers use digest-pinned shell-less Distroless nonroot images

JVM application and migration Dockerfiles SHALL build custom jlink Java 25 runtimes from digest-pinned eclipse-temurin:25-jdk and copy runtime artifacts into digest-pinned gcr.io/distroless/java-base-debian12:nonroot images running as USER 65532:65532 with exec-form ENTRYPOINT directives and zero shells.

#### Scenario: Application JVM Dockerfiles produce shell-less Distroless nonroot images

- **WHEN** `infra/docker/service.Dockerfile`, `infra/docker/gateway.Dockerfile`, or `infra/docker/platform-access.Dockerfile` builds an application service image
- **THEN** the build stage constructs a minimal `jlink` Java 25 runtime from digest-pinned `eclipse-temurin:25-jdk`, the runtime stage uses `gcr.io/distroless/java-base-debian12:nonroot` pinned by immutable SHA-256 digest with `USER 65532:65532`, `infra/docker/gateway.Dockerfile` sets `ENV PORT=8080` and `infra/docker/platform-access.Dockerfile` sets `ENV PORT=8081` so standalone `Healthcheck` probes resolve ports outside Compose, all `/app` artifacts and the `@/app/main-class` JVM argument file are owned by `65532:65532`, `ENTRYPOINT` uses direct exec-form JVM invocation without `/bin/sh -c`, and no `groupadd`, `useradd`, `bash`, `/bin/sh`, or `10001:10001` layers exist in the runtime image

#### Scenario: Migration Dockerfile executes MigrationRunner on Distroless nonroot without a shell

- **WHEN** `infra/docker/migration.Dockerfile` builds a service database migration image
- **THEN** the final stage uses digest-pinned `gcr.io/distroless/java-base-debian12:nonroot` with `USER 65532:65532`, copies the `jlink` runtime, `/app/lib`, and `/app/migration-lib` owned by `65532:65532`, and configures exec-form `ENTRYPOINT` invoking the `jlink` `java` binary directly with `-cp` and `com.subhrodip.placementportal.migration.MigrationRunner`

#### Scenario: Shell invocation inside a packaged JVM or migration container fails

- **WHEN** an operator or test attempts to execute `/bin/sh` or `bash` inside a built JVM application or migration Distroless image
- **THEN** container startup fails because no shell binary is present in the runtime image

### Requirement: Shell-less JVM healthcheck utility and exec-form Compose health probes

Application JVM services SHALL bundle :libs:healthcheck (com.subhrodip.placementportal.health.Healthcheck) in /app/lib/* to probe 127.0.0.1 /api/v1/health with bounded timeouts and exit non-zero unless HTTP 200 is returned. JVM Dockerfiles and infra/compose/docker-compose.yml SHALL use exec-form CMD HEALTHCHECK directives invoking Healthcheck without CMD-SHELL.

#### Scenario: Healthcheck utility returns zero only on HTTP 200 from local health endpoint

- **WHEN** `com.subhrodip.placementportal.health.Healthcheck` from `:libs:healthcheck` executes against a service port using `java.net.HttpURLConnection` (or `java.net.Socket`) with bounded connect and request timeouts, and no `Healthcheck` class exists in `services/platform-runtime` or `/app/healthcheck/platform-runtime.jar`
- **THEN** it queries `http://127.0.0.1:<port>/api/v1/health`, exits `0` when HTTP `200` is returned, and exits non-zero on non-`200` responses, connection refusal, or timeout

#### Scenario: JVM Dockerfiles and Compose replace CMD-SHELL bash healthchecks with exec-form CMD

- **WHEN** `infra/docker/service.Dockerfile`, `infra/docker/gateway.Dockerfile`, `infra/docker/platform-access.Dockerfile`, or `infra/compose/docker-compose.yml` defines a container healthcheck for a JVM application service
- **THEN** the directive uses exec-form `CMD` invoking the `jlink` Java runtime with `-cp /app/lib/*` and `com.subhrodip.placementportal.health.Healthcheck` (without `/app/healthcheck/platform-runtime.jar`), omits `CMD-SHELL` and `bash` `/dev/tcp` probes, and Native services use `["CMD", "/app/service", "--healthcheck"]`

### Requirement: Native GraalVM containers use digest-pinned Distroless cc-debian12 nonroot images

Native GraalVM service images in infra/docker/native-service.Dockerfile SHALL use digest-pinned gcr.io/distroless/cc-debian12:nonroot as USER 65532:65532 without a JRE or shell, copying the verified native executable to /app/service with 0555 permissions and configuring exec-form ENTRYPOINT and HEALTHCHECK probes.

#### Scenario: Native GraalVM image excludes JRE and shell layers

- **WHEN** `infra/docker/native-service.Dockerfile` packages a verified GraalVM native executable
- **THEN** the image bases directly on `gcr.io/distroless/cc-debian12:nonroot` pinned by immutable SHA-256 digest with `USER 65532:65532`, copies the binary to `/app/service` with `0555` permissions and `65532:65532` ownership, omits any JRE or `/bin/sh`, and sets `ENTRYPOINT ["/app/service"]`

#### Scenario: Native container uses exec-form native healthcheck probe

- **WHEN** the container runtime evaluates health for a Native Distroless service container
- **THEN** `HEALTHCHECK` runs exec-form `["CMD", "/app/service", "--healthcheck"]` without spawning a shell or falling back to `CMD kill -0 1`, exiting `0` only when the local service health probe succeeds

### Requirement: Delivery verification tooling validates shell-less Distroless containers without a shell

Python delivery and CI matrix checks SHALL validate USER 65532:65532, exec-form Entrypoint and Healthcheck configurations (/app/lib/* com.subhrodip.placementportal.health.Healthcheck for JVM and /app/service --healthcheck for Native), packaged artifacts via container archive export rather than /bin/sh execution, Distroless SHA-256 base digests, and native container startup under network isolation.

#### Scenario: OCI metadata inspection enforces 65532:65532 and exec-form runtime contracts

- **WHEN** `portal_tools.delivery.oci_artifact.validate_oci_config` and `verify_oci_artifact` inspect an application or migration OCI image
- **THEN** they require `User == "65532:65532"`, verify exec-form `Entrypoint` with zero `/bin/sh` wrappers, require exec-form `CMD` `Healthcheck.Test` using `/app/lib/*` with `com.subhrodip.placementportal.health.Healthcheck` (never `/app/healthcheck/platform-runtime.jar`) on JVM images or `/app/service --healthcheck` on Native images instead of `CMD-SHELL`, and inspect packaged artifacts without executing `/bin/sh` inside the container

#### Scenario: Packaged Docker verification inspects exported container archives instead of running a shell

- **WHEN** `portal_tools.delivery.docker_package.verify_docker_package` verifies buildable Compose images
- **THEN** it inspects Distroless application and migration images via `docker create` and `docker export` tar member and SHA-256 validation, verifying `:libs:healthcheck` in `/app/lib/*` (without `/app/healthcheck/platform-runtime.jar`), rather than `docker run --entrypoint /bin/sh`

#### Scenario: Runtime and native container checks enforce hardened nonroot execution

- **WHEN** `portal_tools.delivery.docker_runtime.validate_runtime_container` and `portal_tools.delivery.native_container.verify_native_container` execute
- **THEN** runtime validation enforces `User == "65532:65532"`, `ReadonlyRootfs: true`, `CapDrop: ALL`, `no-new-privileges:true`, `JAVA_TOOL_OPTIONS`, and exec-form healthcheck, while native container validation verifies `cc-debian12:nonroot` startup under `--network none` with exec-form healthcheck and zero `UnsupportedFeatureError` logs

#### Scenario: CI delivery matrix check validates modular workflows and Distroless digests

- **WHEN** `portal_tools.checks.ci_delivery_matrix` runs against the repository
- **THEN** it verifies the modular GitHub Actions workflow topology, immutable SHA-256 Distroless base digests in Dockerfiles, `USER 65532:65532`, exec-form entrypoints and healthchecks, and alignment of all 11 application services with `infra/compose/docker-compose.yml`

### Requirement: Every CI run produces and attests full run artifacts and CycloneDX SBOMs

Every CI workflow run SHALL build and upload JVM/Native Distroless OCI archives, GraalVM native executables with .sha256 checksums, JARs, installDist archives, CycloneDX SBOMs, JUnit/JaCoCo reports, and SARIF reports. Runs with id-token: write and attestations: write SHALL attest those artifacts via actions/attest-build-provenance@v4, while fork PRs SHALL skip attestation gracefully.

#### Scenario: Reusable CI workflow exports and attests all build and security artifacts

- **WHEN** `.github/workflows/_reusable-ci.yml` runs on a pull request, branch push, or `workflow_dispatch`
- **THEN** it produces and uploads workflow run artifacts containing JVM Distroless OCI image archives for services and migrations, `linux/amd64` and `linux/arm64` Native Distroless OCI image archives, GraalVM native executables with `.sha256` checksums, Java/Kotlin JARs and `installDist` archives under `build/package-evidence/`, CycloneDX SBOMs from both `org.cyclonedx.bom` and `aquasecurity/trivy-action`, JUnit XML test reports, JaCoCo XML/HTML coverage reports, and SARIF vulnerability reports

#### Scenario: Build provenance attestations cover produced binaries, distributions, and OCI archives

- **WHEN** build and packaging jobs finish in `_reusable-ci.yml` on runs granted `id-token: write` and `attestations: write` (`master` and branch pushes, `workflow_dispatch`, and same-repository pull requests)
- **THEN** `actions/attest-build-provenance@v4` generates SLSA/in-toto provenance attestations for the exported JVM and Native Distroless OCI archives, GraalVM native executables, JARs, and `installDist` distribution archives

#### Scenario: Fork pull requests skip provenance attestation gracefully without failing

- **WHEN** `_reusable-ci.yml` runs for an untrusted fork pull request lacking `id-token: write` and `attestations: write` permissions
- **THEN** all build, packaging, SBOM, test, coverage, and SARIF run artifacts are still produced and uploaded, while `actions/attest-build-provenance@v4` steps are skipped cleanly without failing the workflow run

### Requirement: GHCR publishes exclusively attested multi-arch Native Distroless images for application services

GHCR publication at ghcr.io/ohbus/placement-portal-<service> SHALL be restricted exclusively to attested multi-arch linux/amd64 and linux/arm64 Native Distroless OCI images for the 11 application services, pushing immutable sha-<short> and rolling qa tags only on master pushes while keeping pull requests read-only.

#### Scenario: Master push publishes attested multi-arch Native Distroless images for all 11 services

- **WHEN** `ci-branch.yml` executes on a push to `master` with `fetch-depth: 0`
- **THEN** it builds `linux/amd64` on `ubuntu-24.04` and `linux/arm64` on `ubuntu-24.04-arm` across the 22 native matrix legs, pushes each per-arch manifest by digest and uploads a per-leg digest artifact (`ghcr-digest-<service>-<arch>`), assembles the multi-arch OCI index from the 22 downloaded per-leg digest artifacts with `docker buildx imagetools create` for `gateway-service`, `platform-access-service`, `admissions-student-service`, `academics-attendance-service`, `finance-service`, `assessment-result-service`, `communication-service`, `document-service`, `audit-service`, `analytics-service`, and `admin-service` at `ghcr.io/ohbus/placement-portal-<service>`, tags the standardized 12-character `sha-<short>` (`${COMMIT_SHA:0:12}`) and `qa`, and attaches provenance and CycloneDX SBOM attestations

#### Scenario: JVM, migration, and admin-ui artifacts are never pushed to GHCR

- **WHEN** any CI or release workflow runs
- **THEN** JVM Distroless application images, database migration runner images, and `admin-ui` assets are retained only as GitHub Actions run artifacts and are never pushed to `ghcr.io`

#### Scenario: Pull request workflows remain read-only toward GHCR and deployment secrets

- **WHEN** `ci-pr.yml` executes for a same-repository or fork pull request
- **THEN** it does not authenticate to `ghcr.io`, push container manifests, or access deployment environment secrets

### Requirement: Release promotion re-tags verified QA multi-arch digests without rebuilding

Upon GitHub Release publication, release-promote.yml SHALL resolve the verified sha-<short> multi-arch OCI digests in GHCR and promote them to vX.Y.Z, vX.Y, and latest via docker buildx imagetools create without rebuilding binaries or layers, attaching a release digest and CycloneDX SBOM manifest.

#### Scenario: Published release promotes verified QA digests to version and latest tags

- **WHEN** a GitHub Release `vX.Y.Z` is published and triggers `.github/workflows/release-promote.yml` with `fetch-depth: 0` for full tag and commit history
- **THEN** the workflow resolves the standardized 12-character `sha-<short>` (`${COMMIT_SHA:0:12}`) multi-arch OCI index digests for all 11 application services from `ghcr.io/ohbus/placement-portal-<service>`, promotes those digests to `vX.Y.Z`, `vX.Y`, and `latest` using `docker buildx imagetools create` without rebuilding binaries or container layers, and attaches a release digest and CycloneDX SBOM manifest to the GitHub Release

#### Scenario: Release promotion fails closed if any QA digest or attestation is missing

- **WHEN** `release-promote.yml` cannot resolve a verified 12-character `sha-<short>` (`${COMMIT_SHA:0:12}`) multi-arch digest or provenance attestation for any of the 11 application services
- **THEN** promotion aborts with a non-zero exit code before creating `vX.Y.Z`, `vX.Y`, or `latest` tags or invoking production deployment

### Requirement: QA and production environment deployment hooks fail closed on missing configuration

Deployment jobs for GitHub Environments qa and production SHALL gate production behind manual approval, record readiness metadata when QA_DEPLOY_ENABLED or PROD_DEPLOY_ENABLED is disabled, and fail closed with non-zero diagnostics whenever enabled deployments lack required targets, credentials, or verified digests.

#### Scenario: Disabled deployment toggle records readiness without failing or deploying

- **WHEN** `deploy-qa` (`environment: qa`) or `deploy-production` (`environment: production`) executes with `QA_DEPLOY_ENABLED` or `PROD_DEPLOY_ENABLED` unset or not equal to `true`
- **THEN** the job records verified image digests, target tags, and environment readiness diagnostics to the job summary and exits without executing a remote deployment

#### Scenario: Enabled deployment fails closed on missing targets, credentials, or digests

- **WHEN** `QA_DEPLOY_ENABLED` or `PROD_DEPLOY_ENABLED` is `true` and a required deployment target variable, secret credential, or verified GHCR multi-arch digest is missing or empty
- **THEN** the deployment hook exits non-zero with explicit diagnostic output and never falls back to default credentials or unverified tags

#### Scenario: Production deployment waits for GitHub Environment manual approval

- **WHEN** `release-promote.yml` reaches the `deploy-production` job targeting GitHub Environment `production`
- **THEN** GitHub Actions enforces the `production` environment protection rule requiring manual reviewer approval before executing deployment steps

### Requirement: CI enforces CodeQL, Trivy, dependency review, and multi-ecosystem Dependabot governance

Repository security automation SHALL enforce CodeQL SAST across java-kotlin, python, javascript-typescript, and actions, Dependabot across gradle, github-actions, uv, npm, and docker, pull-request dependency-review-action failing on high severity, and Trivy SARIF and CycloneDX SBOM generation.

#### Scenario: CodeQL scans all four repository ecosystems and uploads SARIF

- **WHEN** `.github/workflows/codeql.yml` executes on schedule, pull request, or `master` push
- **THEN** it analyzes `java-kotlin`, `python`, `javascript-typescript`, and `actions` and uploads SARIF results to GitHub Code Scanning

#### Scenario: Trivy and dependency review gate pull requests and produce SARIF and SBOMs

- **WHEN** `ci-pr.yml` or `_reusable-ci.yml` evaluates code and container changes
- **THEN** `actions/dependency-review-action` fails pull requests introducing `high` or higher severity vulnerabilities, and `aquasecurity/trivy-action` scans the repository filesystem and built Distroless OCI images to export SARIF reports to GitHub Security and CycloneDX SBOMs to run artifacts

#### Scenario: Dependabot covers all five dependency ecosystems

- **WHEN** `.github/dependabot.yml` is inspected
- **THEN** update schedules are configured for `gradle`, `github-actions`, `uv`, `npm` under `services/admin-service/frontend`, and `docker` for `infra/docker` and Compose base images

### Requirement: Gradle and CI integrate SonarCloud with fork-PR workflow_run isolation

Gradle SHALL configure org.cyclonedx.bom and org.sonarqube targeting ohbus_placement-portal-backend in organization ohbus with JaCoCo XML paths and generated-code exclusions, while CI runs same-repo SonarCloud directly and isolates untrusted fork pull requests via workflow_run in sonar-fork.yml without exposing SONAR_TOKEN.

#### Scenario: Root Gradle build configures CycloneDX SBOMs and SonarCloud identity

- **WHEN** `gradle/libs.versions.toml` and root `build.gradle.kts` are evaluated
- **THEN** both `org.cyclonedx.bom` and `org.sonarqube` plugins are registered, `sonar {}` configures `sonar.projectKey = "ohbus_placement-portal-backend"`, `sonar.organization = "ohbus"`, `sonar.host.url = "https://sonarcloud.io"`, and `sonar.coverage.jacoco.xmlReportPaths` across subproject JaCoCo XML reports, and generated contract/processor outputs and pure DTOs/records are excluded

#### Scenario: Same-repo runs invoke SonarCloud directly while fork PRs isolate via workflow_run

- **WHEN** a pull request originates from a fork repository versus the upstream repository
- **THEN** same-repository PRs and `master` pushes execute SonarCloud analysis directly when `SONAR_TOKEN` is configured, whereas fork PRs skip secret-requiring analysis in the untrusted `pull_request` workflow and trigger `.github/workflows/sonar-fork.yml` via `workflow_run`, which stages validated static PR sources alongside compiled bytecode and `jacocoTestReport.xml` (rejecting symlinks and `..` traversal, and never checking out or executing untrusted fork Gradle builds or scripts) and passes `sonar.projectKey=ohbus_placement-portal-backend`, `sonar.organization=ohbus`, `sonar.host.url=https://sonarcloud.io`, and exclusions to `sonar-scanner`

### Requirement: CI workflows enforce Node 24 action runtime and persistent multi-layer caching

Modular GitHub Actions workflows SHALL set FORCE_JAVASCRIPT_ACTIONS_TO_NODE24 to true globally and configure persistent caching across Gradle, Python uv, Docker BuildKit type=gha, and SonarCloud caches.

#### Scenario: All modular workflows enforce Node 24 runtime and persistent caches

- **WHEN** `.github/workflows/_reusable-ci.yml`, `ci.yml`, `ci-pr.yml`, `ci-branch.yml`, `release-promote.yml`, `codeql.yml`, and `sonar-fork.yml` are validated
- **THEN** each workflow defines `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'` globally and configures persistent caching via `gradle/actions/setup-gradle` (or `actions/setup-java`), `astral-sh/setup-uv`, BuildKit `type=gha` cache-from/cache-to, and `~/.sonar/cache`
