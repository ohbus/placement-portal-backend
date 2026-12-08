# Proposal: Distroless OCI, GHCR Native Publishing, Rolling QA/Release Promotion, Security Tooling, and SonarCloud CI

## Why

The repository already builds JVM service distributions, migration runners, GraalVM native executables, CycloneDX SBOM metadata, and local Docker images in CI, yet three structural gaps prevent secure, verifiable, end-to-end artifact delivery and supply-chain governance:

1. **Zero GHCR packages published today**: In [`.github/workflows/ci.yml`](../../../.github/workflows/ci.yml), the `delivery-evidence` job only runs `docker compose -p ci-oci -f compose.yaml --profile app build "${{ matrix.artifact }}"` locally on the GitHub Actions runner without `docker/login-action` or any registry push, and the `native-evidence` job builds `ci-native-${{ matrix.service }}:${{ matrix.arch }}` locally, uploads only the workflow artifact `native-${{ matrix.service }}-${{ matrix.arch }}` (native executable, `docker image inspect` JSON, and `.sha256` checksum), and immediately removes the image with `docker image rm --force`. Because no workflow authenticates to `ghcr.io`, builds multi-architecture manifests, or pushes OCI artifacts, `ghcr.io/ohbus` currently contains zero published packages.
2. **Shell-equipped, non-minimal container base images**: All application and migration Dockerfiles (`infra/docker/service.Dockerfile`, `infra/docker/gateway.Dockerfile`, `infra/docker/platform-access.Dockerfile`, `infra/docker/migration.Dockerfile`, and `infra/docker/native-service.Dockerfile`) currently use `eclipse-temurin:25-jre@sha256:4ed132f6832e9804b123e89a849a7b4502756ae64a4ee08ebab939d9d5d0a9fa` with `USER 10001:10001`, `/bin/sh` entrypoints, and `CMD-SHELL` `bash` `/dev/tcp` healthchecks (or `kill -0 1` inside a shell-equipped JRE image for native binaries). Shipping a full Debian/Ubuntu userland, `bash`, `/bin/sh`, and package utilities—and an entire JRE alongside ahead-of-time compiled GraalVM native binaries—unnecessarily expands the CVE surface area and image footprint.
3. **Missing supply-chain attestation, continuous code quality, and automated security/promotion gates**: CI currently lacks SLSA/in-toto build provenance attestations (`actions/attest-build-provenance@v4`), automated container and repository vulnerability scanning (`aquasecurity/trivy-action` SARIF), CodeQL SAST (`codeql.yml`), PR dependency review (`actions/dependency-review-action`), multi-ecosystem Dependabot updates, SonarCloud quality/coverage gates (`ohbus_placement-portal-backend`), and a digest-preserving promotion pipeline from rolling `qa` deployments on `master` to manually approved `production` releases.

Closing these gaps requires moving runtime containers to pinned Google Distroless `nonroot` (`65532:65532`) images with shell-less exec-form entrypoints and healthchecks, splitting registry publication from full workflow run-artifact retention, and modularizing GitHub Actions workflows with fail-closed security and promotion controls.

## What Changes

### 1. BREAKING: Distroless Container Migration and Shell-Less Runtime Contract

- **BREAKING**: Migrate all application and migration containers from shell-equipped `eclipse-temurin:25-jre` images running as `USER 10001:10001` to shell-less Distroless images running as `USER 65532:65532` with exec-form `ENTRYPOINT` and exec-form `HEALTHCHECK`. External automation, sidecars, CI scripts, or operator workflows that invoke `/bin/sh`, `bash`, `/usr/bin/env`, or expect UID/GID `10001:10001` inside application or migration containers will break and must migrate to the shell-less contract.
- **JVM Application & Migration Images (`infra/docker/service.Dockerfile`, `infra/docker/gateway.Dockerfile`, `infra/docker/platform-access.Dockerfile`, `infra/docker/migration.Dockerfile`)**:
  - Retain `eclipse-temurin:25-jdk` (digest-pinned) in the build stage and add `jlink` custom Java 25 runtime generation containing only the required JDK modules.
  - Migrate the final runtime stage to `gcr.io/distroless/java-base-debian12:nonroot` pinned by immutable SHA-256 digest, running as `USER 65532:65532` (`nonroot`).
  - Eliminate `/bin/sh -c` wrappers and `groupadd`/`useradd` shell layers; copy the `jlink` runtime, application JARs/dependencies, and an `@/app/main-class` (or JVM exec argument file) owned by `65532:65532` into `/app`.
  - Switch `ENTRYPOINT` to direct exec-form JVM invocation (using `@/app/main-class` for application services and direct `-cp` `com.subhrodip.placementportal.migration.MigrationRunner` invocation for `migration.Dockerfile`).
- **Native GraalVM Service Images (`infra/docker/native-service.Dockerfile`)**:
  - Migrate the runtime base image from `eclipse-temurin:25-jre` to `gcr.io/distroless/cc-debian12:nonroot` pinned by immutable SHA-256 digest, running as `USER 65532:65532` (`nonroot`).
  - Copy the verified GraalVM native executable directly to `/app/service` with `0555` permissions owned by `65532:65532`, eliminating the shell wrapper (`["/bin/sh", "-c", "exec /app/bin/$SERVICE"]`) and removing the full JRE from native containers.
  - Configure exec-form `ENTRYPOINT ["/app/service"]` and exec-form `HEALTHCHECK` (`["CMD", "/app/service", "--healthcheck"]` or direct native probe replacing `CMD kill -0 1`).
- **Shell-Less Healthcheck Utility (`:libs:healthcheck`) & Compose Alignment**:
  - Introduce a single unified `Healthcheck.kt` (`com.subhrodip.placementportal.health.Healthcheck`) in `:libs:healthcheck` (`libs/healthcheck`), wired into JVM application services via `installDist` (`/app/lib/*`) and used by both JVM `HEALTHCHECK` and native `--healthcheck` probes (invoked before `Micronaut.run` in each service `Application.kt`), using bounded connect/request timeouts to query `http://127.0.0.1:<port>/api/v1/health` and exit non-zero unless HTTP `200` is returned.
  - Update `HEALTHCHECK` directives across `service.Dockerfile`, `gateway.Dockerfile`, `platform-access.Dockerfile`, and `infra/compose/docker-compose.yml` from `CMD-SHELL` (`bash -c "exec 3<>/dev/tcp/..."`) to exec-form `CMD` invoking the Distroless `jlink` Java runtime against `com.subhrodip.placementportal.health.Healthcheck` on `/app/lib/*` (or `/app/service --healthcheck` for native images).
- **Python Delivery Verification & CI Matrix Tooling Alignment**:
  - Update `tools/src/portal_tools/delivery/oci_artifact.py` (`validate_oci_config`, `verify_oci_artifact`) to expect `User == "65532:65532"`, exec-form `Entrypoint` (no `/bin/sh`), exec-form `Healthcheck.Test` (`CMD` instead of `CMD-SHELL`), and verify packaged runtime artifacts without spawning `/bin/sh` inside the Distroless container.
  - Update `tools/src/portal_tools/delivery/docker_package.py` (`verify_docker_package`) so buildable Distroless service and migration images are verified via container filesystem/archive inspection (`docker create` + `docker export` / tar member & SHA-256 verification) rather than `docker run --entrypoint /bin/sh`.
  - Update `tools/src/portal_tools/delivery/docker_runtime.py` (`validate_runtime_container`) to enforce `User == "65532:65532"` alongside read-only rootfs, `CapDrop: ALL`, `no-new-privileges:true`, `JAVA_TOOL_OPTIONS`, and explicit exec-form healthcheck.
  - Update `tools/src/portal_tools/delivery/native_container.py` (`verify_native_container`) for Distroless `cc-debian12:nonroot` native container startup and exec-form healthcheck validation.
  - Update `tools/src/portal_tools/checks/ci_delivery_matrix.py` and `tools/tests/test_delivery_artifacts.py` (plus related delivery tests) to reflect the modular workflow topology, Distroless SHA-256 base digests, `USER 65532:65532`, and exec-form runtime/healthcheck invariants.

### 2. GHCR vs. GitHub Actions Run Artifacts Split

Establish a strict separation between what is pushed to the GitHub Container Registry (`ghcr.io`) and what is retained as downloadable, attested GitHub Actions workflow run artifacts:

- **GHCR (`ghcr.io/ohbus/placement-portal-<service>`) — Multi-Arch Native Distroless OCI Images ONLY**:
  - Publish **exclusively** attested multi-architecture (`linux/amd64` + `linux/arm64`) **Native Distroless OCI images** for the 11 application services:
    - `gateway-service`
    - `platform-access-service`
    - `admissions-student-service`
    - `academics-attendance-service`
    - `finance-service`
    - `assessment-result-service`
    - `communication-service`
    - `document-service`
    - `audit-service`
    - `analytics-service`
    - `admin-service`
  - JVM Distroless application images, migration images, and standalone `admin-ui` assets are **not** published to GHCR.
  - **Push to `master` (`ci-branch.yml`)**: Build `linux/amd64` and `linux/arm64` Native Distroless images on dedicated architecture runners (`ubuntu-24.04` and `ubuntu-24.04-arm`), push per-arch manifests by digest, assemble the multi-arch OCI index via `docker buildx imagetools create`, and push immutable `sha-<short>` plus rolling `qa` tags to `ghcr.io/ohbus/placement-portal-<service>`. Attest image provenance and CycloneDX SBOMs using `actions/attest-build-provenance@v4` (and SBOM attestation), then trigger the `deploy-qa` job targeting GitHub Environment `qa`.
  - **GitHub Release (`release: published` in `release-promote.yml`)**: Promote the already-verified, QA-tested `sha-<short>` multi-arch image digests to `vX.Y.Z`, `vX.Y`, and `latest` using `docker buildx imagetools create` **without rebuilding** any binaries or container layers. Generate and attach a release digest + CycloneDX SBOM manifest to the GitHub Release, and gate production deployment behind GitHub Environment `production` manual approval.
- **GitHub Actions Run Artifacts — All Build, Packaging, Coverage, and Security Outputs**:
  - Every CI run produces and uploads **all** build outputs, while `actions/attest-build-provenance@v4` executes on trusted runs (`master`/branch pushes, `workflow_dispatch`, and same-repo PRs granted `id-token: write` and `attestations: write`); fork PRs still produce and upload all run artifacts without failing on read-only fork token permissions:
    - Attested **JVM Distroless OCI image archives** (OCI/Docker tarballs for application services and migration runners)
    - Attested **Native Distroless OCI image archives** (`linux/amd64` and `linux/arm64`)
    - Attested **GraalVM native executables** + `.sha256` checksums (`native-<service>-<arch>`)
    - Attested **Java/Kotlin JARs and `installDist` distribution archives** (`build/package-evidence/` and service distribution archives)
    - **CycloneDX SBOMs** generated both at Gradle dependency resolution time (`org.cyclonedx.bom`) and on built containers/filesystems (Trivy CycloneDX SBOMs)
    - **JUnit XML test reports**, **JaCoCo XML/HTML coverage reports**, and **SARIF security scan reports**.

### 3. SonarCloud and Gradle Build Integration

- Add `org.cyclonedx.bom` and `org.sonarqube` plugins (compatible with Gradle 9.9.1) to `gradle/libs.versions.toml`, configure `org.cyclonedx.bom` across subprojects/root so `bom.json` captures full service and library dependencies, and wire `org.sonarqube` into root `build.gradle.kts` (alongside convention/subproject JaCoCo XML reporting configuration).
- Configure root `build.gradle.kts` with the exact SonarCloud identity properties:
  ```kotlin
  sonar {
      properties {
          property("sonar.projectKey", "ohbus_placement-portal-backend")
          property("sonar.organization", "ohbus")
      }
  }
  ```
  alongside `sonar.host.url` (`https://sonarcloud.io`), `sonar.coverage.jacoco.xmlReportPaths` pointing to subproject JaCoCo XML reports, and exclusions for generated contract/processor outputs and pure DTOs/records so coverage and static quality metrics remain accurate.

### 4. Modular Workflows, Security Tooling, Fork-Safe SonarCloud, Environments, and Docs

- **Modular GitHub Actions Workflows (`.github/workflows/`)**:
  - `_reusable-ci.yml`: Reusable core workflow encapsulating `contract-and-structure`, Gradle tests/coverage/JARs/`installDist`/CycloneDX SBOMs, JVM Distroless OCI image builds and archive export, multi-arch GraalVM native compilation and Native Distroless OCI packaging, Trivy vulnerability + SBOM scanning, provenance attestation via `actions/attest-build-provenance@v4` on trusted runs (`master`/branch pushes, `workflow_dispatch`, and same-repo PRs granted `id-token: write` and `attestations: write`), and artifact uploads.
  - `ci.yml` / `ci-pr.yml` / `ci-branch.yml`: Split pull-request verification (`ci-pr.yml`) from trusted branch/master execution (`ci-branch.yml`), keeping PR runs strictly read-only with respect to GHCR and deployment secrets while enabling `actions/dependency-review-action` (`fail-on-severity: high`) on PRs and GHCR `sha-<short>`/`qa` publishing + `deploy-qa` on `master`. Fork PRs still produce and upload all run artifacts without failing on read-only fork token permissions (skipping provenance attestation and `security-events` SARIF uploads when token permissions are read-only).
  - `release-promote.yml`: Handles `release: published` digest-only promotion via `docker buildx imagetools create`, attaches release digest/SBOM manifests, and triggers `environment: production` rollout only after manual environment approval.
  - `codeql.yml`: Runs CodeQL SAST on schedule, PRs, and `master` pushes, uploading SARIF findings to GitHub Code Scanning.
  - `sonar-fork.yml`: Runs fork-safe SonarCloud analysis via `workflow_run` isolation without exposing `SONAR_TOKEN` to untrusted fork code: it stages validated static PR source files, compiled bytecode, and JaCoCo XML reports onto a trusted checkout (rejecting symlinks and path traversal) and runs `sonar-scanner` CLI with `ohbus_placement-portal-backend` / `ohbus` without executing untrusted fork build scripts.
- **Security Scanning, Dependabot, Node 24 Runtime, and Caching**:
  - Add `.github/dependabot.yml` covering `gradle`, `github-actions`, `uv`, `npm` (`services/admin-service/frontend`), and `docker` (`infra/docker` / Compose base images).
  - Run `actions/dependency-review-action` on pull requests with `fail-on-severity: high`.
  - Run `aquasecurity/trivy-action` against both the repository/filesystem and built Distroless OCI images, exporting SARIF reports to GitHub Security and CycloneDX SBOMs to run artifacts.
  - Set `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'` globally across workflows and configure persistent caching for Gradle (`gradle/actions/setup-gradle` / `actions/setup-java`), `uv` (`astral-sh/setup-uv`), Docker BuildKit (`type=gha`), and SonarCloud (`~/.sonar/cache`).
- **GitHub Environments (`qa`, `production`) & Operations Runbook (`docs/operations.md`)**:
  - Define `deploy-qa` (`environment: qa`) and `deploy-production` (`environment: production`) jobs with explicit enable toggles (`QA_DEPLOY_ENABLED`, `PROD_DEPLOY_ENABLED`) and **fail-closed** deployment hooks: when `QA_DEPLOY_ENABLED` or `PROD_DEPLOY_ENABLED` is unset or `!= 'true'`, the deployment job records verified digest readiness (`SKIPPED_DISABLED`) and exits `0` without failing CI; when enabled (`== 'true'`), it fails closed (exits non-zero with explicit diagnostics) if required deployment targets, credentials, or verified digests are missing or invalid, rather than falling back to default credentials or unverified tags.
  - Update `docs/operations.md` to document the Distroless shell-less runtime and `:libs:healthcheck` `Healthcheck` contract, GHCR Native Distroless image tags (`sha-<short>`, `qa`, `vX.Y.Z`, `vX.Y`, `latest`), digest-only release promotion, workflow run artifact & attestation verification, Trivy/CodeQL/Dependabot/SonarCloud governance, and `qa`/`production` enable-gated, fail-closed deployment prerequisites.

## Capabilities

### New Capabilities

None. All container packaging, CI workflow, registry publishing, promotion, security scanning, and delivery verification requirements belong within the existing `platform/local-development-and-delivery` capability.

### Modified Capabilities

- `platform/local-development-and-delivery`: Expand the delivery and CI contract to require digest-pinned Distroless `nonroot` (`65532:65532`) shell-less OCI images (`java-base-debian12:nonroot` + `jlink` for JVM/migration images, `cc-debian12:nonroot` for GraalVM native images) with unified `:libs:healthcheck` `Healthcheck.kt` and exec-form entrypoints/healthchecks; define the strict GHCR (multi-arch Native Distroless images only, `sha-<short>`/`qa` on `master`, digest-only promotion on `release: published`) vs. GitHub Actions Run Artifacts (all archives, binaries, JARs/`installDist`, CycloneDX SBOMs, coverage, and SARIF reports, attested on trusted runs and uploaded without token-permission failures on fork PRs) split; require Gradle 9.9.1 multi-project `org.cyclonedx.bom` and `org.sonarqube` (`ohbus_placement-portal-backend` / `ohbus`) integration; and require modular workflows (`_reusable-ci.yml`, `ci.yml`, `ci-pr.yml`, `ci-branch.yml`, `release-promote.yml`, `codeql.yml`, `sonar-fork.yml`), `dependabot.yml`, `dependency-review-action`, `trivy-action`, `actions/attest-build-provenance@v4`, `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24`, and enable-gated, fail-closed `qa`/`production` environment hooks.

## Impact

- **Container & Runtime Layer**:
  - Modifies `infra/docker/service.Dockerfile`, `infra/docker/gateway.Dockerfile`, `infra/docker/platform-access.Dockerfile`, `infra/docker/migration.Dockerfile`, `infra/docker/native-service.Dockerfile`, and `infra/compose/docker-compose.yml`.
  - Adds `:libs:healthcheck` (`libs/healthcheck/src/main/kotlin/com/subhrodip/placementportal/health/Healthcheck.kt` and unit tests), wires it into JVM application services via `installDist` (`/app/lib/*`), and updates the 11 native service `Application.kt` entrypoints so both JVM `HEALTHCHECK` and native `--healthcheck` probes share the single unified `Healthcheck`.
  - **BREAKING** for any external automation or local debugging script assuming `/bin/sh`, `bash`, or `10001:10001` inside runtime containers.
- **Gradle & Quality Tooling**:
  - Modifies `gradle/libs.versions.toml`, `settings.gradle.kts`, `build-logic`, and root/subproject Gradle configuration (compatible with Gradle 9.9.1) to add `org.cyclonedx.bom` across subprojects/root so `bom.json` captures full service and library dependencies, and `org.sonarqube` with `sonar.projectKey = "ohbus_placement-portal-backend"` and `sonar.organization = "ohbus"`.
- **Python Delivery Tooling & Tests**:
  - Modifies `tools/src/portal_tools/delivery/oci_artifact.py`, `tools/src/portal_tools/delivery/docker_package.py`, `tools/src/portal_tools/delivery/docker_runtime.py`, `tools/src/portal_tools/delivery/native_container.py`, `tools/src/portal_tools/checks/ci_delivery_matrix.py`, and `tools/tests/test_delivery_artifacts.py` (plus any affected test assertions in `tools/tests/`).
- **CI/CD, Registry, Security & Documentation**:
  - Replaces/refactors `.github/workflows/ci.yml` into `_reusable-ci.yml`, `ci.yml`, `ci-pr.yml`, `ci-branch.yml`, `release-promote.yml`, `codeql.yml`, and `sonar-fork.yml`, and adds `.github/dependabot.yml`.
  - Publishes multi-arch Native Distroless images for the 11 application services to `ghcr.io/ohbus/placement-portal-<service>` with immutable provenance and CycloneDX SBOM attestations, and requires GitHub repository configuration for `qa` and `production` environments, `SONAR_TOKEN`, and fail-closed deployment hooks.
  - Updates `docs/operations.md` and `openspec/specs/platform/local-development-and-delivery/spec.md` (via this change's delta spec, design, and tasks).
