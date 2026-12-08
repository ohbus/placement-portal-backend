# Technical Design: Distroless OCI, GHCR Native Publishing, Rolling QA/Release Promotion, Security Tooling, and SonarCloud CI

## Context

The `placement-portal-backend` repository comprises 11 Micronaut/Kotlin 25 JVM microservices (`gateway-service`, `platform-access-service`, `admissions-student-service`, `academics-attendance-service`, `finance-service`, `assessment-result-service`, `communication-service`, `document-service`, `audit-service`, `analytics-service`, and `admin-service` with an Angular `admin-ui` frontend), a shared `services/platform-runtime` module, a shared `libs/errors` library, a dedicated Flyway `infra/migration-runner` module backing 10 service migration containers, 4 infrastructure initialization containers (`postgres`, `admin-db-init`, `kafka-init`, `minio-init`), and Python 3.13 verification tooling under `tools/` managed via `uv`.

Today, container packaging and GitHub Actions CI exhibit three coupled structural deficits:

1. **Shell-equipped, non-minimal container runtime layers**:
   - `infra/docker/service.Dockerfile`, `infra/docker/gateway.Dockerfile`, `infra/docker/platform-access.Dockerfile`, and `infra/docker/migration.Dockerfile` build with `eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3` and deploy onto `eclipse-temurin:25-jre@sha256:4ed132f6832e9804b123e89a849a7b4502756ae64a4ee08ebab939d9d5d0a9fa` with `groupadd`/`useradd` layers (`USER 10001:10001`), `/bin/sh -c` entrypoints, and `CMD-SHELL` `bash` `/dev/tcp` healthchecks (mirrored across all 11 application services in `infra/compose/docker-compose.yml`).
   - `infra/docker/native-service.Dockerfile` copies an ahead-of-time compiled GraalVM ELF executable into a full `eclipse-temurin:25-jre` image with `USER 10001:10001`, `/bin/sh -c "exec /app/bin/$SERVICE"`, and a process-only `CMD kill -0 1` healthcheck.
   - Python verification modules (`portal_tools.delivery.oci_artifact`, `portal_tools.delivery.docker_package`, `portal_tools.delivery.docker_runtime`, `portal_tools.delivery.native_container`) assume `User == "10001:10001"`, `CMD-SHELL`, and `docker run --entrypoint /bin/sh` execution inside packaged images.
2. **Monolithic, local-only CI without registry publishing or provenance**:
   - `.github/workflows/ci.yml` builds Compose and native images locally, uploads only `native-<service>-<arch>` (the executable, `docker image inspect` JSON, and `.sha256`), and deletes every image without logging into `ghcr.io`, assembling multi-architecture OCI indexes (`linux/amd64` + `linux/arm64`), or generating SLSA/in-toto build provenance attestations (`actions/attest-build-provenance@v4`).
   - JVM Distroless OCI image archives, Native Distroless OCI image archives, JARs, `installDist` archives, Gradle CycloneDX SBOMs, JUnit XML, JaCoCo XML/HTML reports, and SARIF security reports are not uniformly exported and attested across runs.
3. **Missing continuous quality, dependency governance, and release promotion**:
   - `gradle/libs.versions.toml` and root `build.gradle.kts` lack `org.cyclonedx.bom` and `org.sonarqube` (`sonar.projectKey = "ohbus_placement-portal-backend"`, `sonar.organization = "ohbus"`).
   - No workflows exist for fork-safe SonarCloud PR analysis (`sonar-fork.yml`), CodeQL SAST (`codeql.yml`), PR dependency vulnerability blocking (`dependency-review-action`), Trivy repository + container SARIF/SBOM scanning (`aquasecurity/trivy-action`), multi-ecosystem Dependabot updates (`.github/dependabot.yml`), or digest-only promotion from `qa` (`sha-<short>`) to `production` (`vX.Y.Z`, `vX.Y`, `latest`).

This design specifies the exact architecture, container contracts, Python verification adaptations, Gradle plugin configuration, modular GitHub Actions workflow topology, security guardrails, and environment promotion gates required to implement the approved `proposal.md` and delta specification (`openspec/changes/ci-cd-ghcr-distroless-security-sonar/specs/platform/local-development-and-delivery/spec.md`).

---

## Goals / Non-Goals

### Goals

- **Shell-less Distroless `nonroot` (`65532:65532`) runtime images**:
  - Migrate `service.Dockerfile`, `gateway.Dockerfile`, `platform-access.Dockerfile`, and `migration.Dockerfile` to custom Java 25 `jlink` runtimes packaged on digest-pinned `gcr.io/distroless/java-base-debian12:nonroot` with `@/app/main-class` JVM argfile / direct `-cp` exec-form entrypoints and zero shell layers.
  - Migrate `native-service.Dockerfile` to digest-pinned `gcr.io/distroless/cc-debian12:nonroot` with `/app/service` (`0555`, `65532:65532`), exec-form `ENTRYPOINT ["/app/service"]`, and exec-form `HEALTHCHECK ["CMD", "/app/service", "--healthcheck"]` without any JRE or shell.
  - Replace all `CMD-SHELL` `bash` `/dev/tcp` healthchecks in Dockerfiles and `infra/compose/docker-compose.yml` with exec-form `CMD` invoking a single unified `com.subhrodip.placementportal.health.Healthcheck` (`libs/healthcheck/src/main/kotlin/com/subhrodip/placementportal/health/Healthcheck.kt`) using `java.net.HttpURLConnection` (or `java.net.Socket`) with bounded 3-second connect/read timeouts and strict HTTP `200` check, shared across both JVM (`/opt/java/bin/java -cp /app/lib/* com.subhrodip.placementportal.health.Healthcheck`) and Native (`/app/service --healthcheck` calling `Healthcheck.probe(defaultPort = <PORT>)`) containers.
- **Shell-less Python delivery verification**:
  - Refactor `portal_tools.delivery.oci_artifact`, `portal_tools.delivery.docker_package`, `portal_tools.delivery.docker_runtime`, `portal_tools.delivery.native_container`, and `portal_tools.checks.ci_delivery_matrix` (plus unit tests in `tools/tests/`) to validate `65532:65532`, exec-form entrypoints/healthchecks, container exports via `docker create` + `docker export` tar inspection (no `docker run --entrypoint /bin/sh`), and modular workflow invariants.
- **Strict GHCR vs. GitHub Actions Run Artifacts separation**:
  - Publish **exclusively** attested multi-arch (`linux/amd64` + `linux/arm64`) Native Distroless images for the 11 application services to `ghcr.io/ohbus/placement-portal-<service>` (`sha-<short>` using 12-char SHA prefix and `qa` on `master`; digest-only promotion to `vX.Y.Z`, `vX.Y`, and `latest` on `release: published`).
  - Retain as GitHub Actions Run Artifacts on all CI runs—and attest via `actions/attest-build-provenance@v4` when `enable_attestations` is enabled (`ci-branch.yml`, `ci.yml`, and same-repo PRs in `ci-pr.yml`; fork PRs upload artifacts without OIDC attestation)—all JVM Distroless OCI archives, Native Distroless OCI archives, GraalVM native binaries + `.sha256`, JARs, `installDist` archives, CycloneDX SBOMs (`org.cyclonedx.bom` + Trivy), JUnit XML, JaCoCo XML/HTML, and SARIF reports.
- **Gradle CycloneDX + SonarCloud + Modular Security CI**:
  - Configure `org.cyclonedx.bom` and `org.sonarqube` (`ohbus_placement-portal-backend` / `ohbus`) in `gradle/libs.versions.toml` and root `build.gradle.kts`.
  - Refactor `.github/workflows/ci.yml` into `_reusable-ci.yml`, `ci.yml`, `ci-pr.yml`, `ci-branch.yml`, `release-promote.yml`, `codeql.yml`, and `sonar-fork.yml`, add `.github/dependabot.yml`, enforce `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'`, configure multi-layer caching, and enforce fail-closed `qa`/`production` deployment hooks.

### Non-Goals

- Migrating `infra/docker/kafka-init.Dockerfile`, `infra/docker/minio-init.Dockerfile`, or `infra/docker/postgres-init.Dockerfile` to Distroless or pushing them to GHCR (see Decision 8).
- Publishing JVM application images, Flyway migration runner images, or standalone `admin-ui` bundles to `ghcr.io`.
- Rebuilding application source or native binaries during `release-promote.yml` (promotion operates strictly on existing GHCR multi-arch `sha-<short>` image digests).
- Provisioning live Kubernetes/VM target infrastructure inside this repository (the deployment hooks validate environment variables/secrets/digests and fail closed when enabled without valid configuration).

---

## Architecture & Component Specifications

### 1. Container Multi-Stage Build Pipelines

The following diagram illustrates the three container packaging pipelines and their resulting shell-less `nonroot` (`65532:65532`) runtime images.

```mermaid
flowchart LR
    subgraph JVM_Pipeline["JVM Service Images (service.Dockerfile, gateway.Dockerfile, platform-access.Dockerfile)"]
        J1["Stage 1: eclipse-temurin:25-jdk@sha256\n./gradlew :services:SVC:installDist"]
        J2["Stage 1: jdeps + jlink\nCustom Java 25 JRE at /opt/java\n+ /app/main-class argfile\n+ /app/lib/healthcheck-*.jar (via :libs:healthcheck)"]
        J3["Stage 2: gcr.io/distroless/java-base-debian12:nonroot@sha256\nUSER 65532:65532\nCOPY --chown=65532:65532 /opt/java, /app\nENTRYPOINT [/opt/java/bin/java, @/app/main-class]\nHEALTHCHECK CMD [/opt/java/bin/java, -cp, /app/lib/*, ...health.Healthcheck]"]
        J1 --> J2 --> J3
    end

    subgraph Mig_Pipeline["Migration Runner Images (migration.Dockerfile)"]
        M1["Stage 1: eclipse-temurin:25-jdk@sha256\n./gradlew :services:SVC:installDist :infra:migration-runner:installDist"]
        M2["Stage 1: jdeps + jlink\nCustom Java 25 JRE at /opt/java\n(/app/lib + /app/migration-lib)"]
        M3["Stage 2: gcr.io/distroless/java-base-debian12:nonroot@sha256\nUSER 65532:65532\nCOPY --chown=65532:65532 /opt/java, /app/lib, /app/migration-lib\nENTRYPOINT [/opt/java/bin/java, -cp, /app/migration-lib/*:/app/lib/*, ...MigrationRunner]"]
        M1 --> M2 --> M3
    end

    subgraph Native_Pipeline["Native GraalVM Images (native-service.Dockerfile)"]
        N1["CI Runner (ubuntu-24.04 amd64 / ubuntu-24.04-arm arm64)\ngraalvm/setup-graalvm@v1 Java 25\n./gradlew :services:SVC:nativeCompile"]
        N2["portal_tools.delivery.native_artifact\nELF arch verification + sha256sum\nStage to native-staging/SVC/SVC"]
        N3["gcr.io/distroless/cc-debian12:nonroot@sha256\nUSER 65532:65532\nCOPY --chown=65532:65532 --chmod=0555 binary to /app/service\nENTRYPOINT [/app/service]\nHEALTHCHECK CMD [/app/service, --healthcheck]"]
        N1 --> N2 --> N3
    end
```

### 2. End-to-End CI/CD, GHCR Native-Only Publishing, Attestation, Promotion, and Fork-Safe SonarCloud Topology

The following diagram maps the modular workflow architecture across pull requests (same-repo and fork), `master` branch pushes, GitHub Releases, and scheduled/event security scans.

```mermaid
flowchart TD
    PR["Pull Request Event"] --> CIPR["ci-pr.yml\n(read-only GHCR, no deploy secrets;\nid-token/attestations write for same-repo PRs)"]
    CIPR --> DEP["actions/dependency-review-action\n(fail-on-severity: high)"]
    CIPR --> RCI_PR["_reusable-ci.yml\n(publish_ghcr=false,\nenable_attestations=non-fork)"]
    CIPR -->|"Same-repo PR + SONAR_TOKEN"| SONAR_DIRECT["Gradle sonar task\n(ohbus_placement-portal-backend)"]
    CIPR -->|"Fork PR uploads sonar-fork-artifacts\n& completes"| SONAR_FORK["sonar-fork.yml (workflow_run)\nCheckout trusted master; verify PR open + head_sha via API\nPython-validate archive (reject symlinks/hardlinks/specials/abs/..) -> overlay onto master workspace\nResolve explicit comma-separated dirs -> sonar-scanner CLI with -Dsonar.projectBaseDir & SONAR_TOKEN"]

    PUSH["Push to master / main"] --> CIBR["ci-branch.yml"]
    CIBR --> RCI_BR["_reusable-ci.yml\n(publish_ghcr=true, enable_attestations=true)"]

    DISP["Manual workflow_dispatch"] --> CI_MAN["ci.yml"]
    CI_MAN --> RCI_MAN["_reusable-ci.yml\n(publish_ghcr=false, enable_attestations=true)"]

    subgraph CoreCI["_reusable-ci.yml Execution Graph"]
        CS["contract-and-structure\nOpenSpec, ruff, pytest, ci_delivery_matrix, make ci"]
        GQA["gradle-build-sbom-sonar\nGradle test, JaCoCo XML, JARs, installDist,\ncyclonedxBom, Trivy FS SARIF/SBOM,\n+ sonar-fork-artifacts on fork PRs"]
        JVM["jvm-distroless-oci\n11 app + 10 migration Distroless images\nVerify via oci_artifact + docker_package (docker export)\nTrivy OCI SARIF/SBOM -> export .tar.zst"]
        NAT["native-distroless-oci\n11 services x (amd64 + arm64)\nnativeCompile -> native_artifact -> native-service.Dockerfile\nVerify native_container (--network none)\nExport binary + .sha256 + OCI .tar.zst\n+ ghcr-digest-SVC-ARCH when publish_ghcr=true"]
        UPL["actions/upload-artifact@v4 (all runs)\nRun Artifacts: JARs, installDist, binaries,\nJVM & Native OCI archives, SBOMs, JUnit, JaCoCo, SARIF"]
        ATT["actions/attest-build-provenance@v4\n(ONLY when inputs.enable_attestations == true;\nskipped on fork PRs where token is downgraded)"]
        REC["recovery-evidence + full-verification\n(Testcontainers + isolated Compose full stack)"]

        CS --> GQA
        CS --> JVM
        CS --> NAT
        GQA --> UPL
        JVM --> UPL
        NAT --> UPL
        UPL --> ATT
        JVM --> REC
        NAT --> REC
    end

    RCI_BR -->|"22 ghcr-digest-SVC-ARCH artifacts"| GHCR_IDX["publish-native-multiarch: fail closed unless all 22 present\ndocker buildx imagetools create -> ghcr.io/ohbus/placement-portal-SVC\nTags: sha-SHORT (12-char), qa\nactions/attest-build-provenance@v4"]
    GHCR_IDX --> DEPLOY_QA["deploy-qa (environment: qa)\nCheck vars.QA_DEPLOY_ENABLED\nRecord digests or fail-closed deploy"]

    REL["GitHub Release Published (vX.Y.Z)"] --> RELP["release-promote.yml"]
    RELP --> VERIFY["Resolve & verify sha-SHORT multi-arch digests\n+ provenance attestations for all 11 services\n(NO rebuild)"]
    VERIFY --> PROMOTE["docker buildx imagetools create\nTags: vX.Y.Z, vX.Y, latest\nAttach Release Digest & CycloneDX SBOM Manifest"]
    PROMOTE --> DEPLOY_PROD["deploy-production (environment: production)\nManual Reviewer Approval\nCheck vars.PROD_DEPLOY_ENABLED\nRecord digests or fail-closed deploy"]

    SCHED["Schedule / PR / Push"] --> CODEQL["codeql.yml\n(java-kotlin, python, javascript-typescript, actions)\nSARIF -> GitHub Code Scanning"]
```

---

## Decisions

### Decision 1: `eclipse-temurin:25-jdk` `jlink` Custom JRE + `gcr.io/distroless/java-base-debian12:nonroot` + `@/app/main-class` Argfile + Unified `:libs:healthcheck`

#### Technical Specification

1. **Base Images & Digest Pinning**:
   - **Builder stage**: `eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3` (retained from existing Dockerfiles and updatable via Dependabot `docker`).
   - **Runtime stage**: `gcr.io/distroless/java-base-debian12:nonroot@sha256:<pinned-digest>` (immutable SHA-256 digest resolved from `gcr.io/distroless/java-base-debian12:nonroot` multi-arch manifest index supporting `linux/amd64` and `linux/arm64` during implementation and verified by `ci_delivery_matrix.py`).
   - **Runtime identity & explicit service `ENV`**: `USER 65532:65532` (Distroless `nonroot` UID/GID), `WORKDIR /app`. All `groupadd`, `useradd`, `chown` shell layers (`RUN ...`) are eliminated; ownership is applied directly at copy time using `COPY --chown=65532:65532`. Every JVM application Dockerfile sets `SERVICE`, `PORT`, and `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp` explicitly:
     - `infra/docker/service.Dockerfile`: `ENV SERVICE=${SERVICE} PORT=${PORT} JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp`
     - `infra/docker/gateway.Dockerfile`: `ENV SERVICE=gateway-service PORT=8080 JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp`
     - `infra/docker/platform-access.Dockerfile`: `ENV SERVICE=platform-access-service PORT=8081 JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp`
     - `infra/docker/migration.Dockerfile`: `ENV JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp`

2. **Custom `jlink` Java 25 Runtime Construction**:
   - In `service.Dockerfile`, `gateway.Dockerfile`, and `platform-access.Dockerfile`, the builder stage builds only the target service distribution (`:libs:healthcheck` is already wired as an `implementation` dependency of `:services:*` `application` projects via `erp.service-conventions.gradle.kts`, so `healthcheck-*.jar` lands directly inside `/workspace/services/${SERVICE}/build/install/${SERVICE}/lib/` with zero extra Gradle build targets or `*-sources.jar` filtering, while `:infra:migration-runner` is excluded):
     ```dockerfile
     RUN ./gradlew ":services:${SERVICE}:installDist" --no-daemon
     ```
   - `jdeps` computes the transitive JDK module dependencies across the service's packaged JARs (`/workspace/services/${SERVICE}/build/install/${SERVICE}/lib/*.jar`) and unions them with required dynamic/service-loader modules (`jdk.crypto.ec`, `java.management`, `java.naming`, `java.net.http`, `java.sql`, `java.xml`, `java.instrument`, `jdk.unsupported` for Netty direct-buffer access, TLS/JWKS, Hikari/JMX, and service `HttpClient` callers; note that `:libs:healthcheck` itself uses only `java.net.HttpURLConnection` / `java.net.Socket`, which are covered by minimal `java.base` and require no `java.net.http`):
     ```dockerfile
     RUN MODS=$(jdeps --ignore-missing-deps -q --recursive --multi-release 25 --print-module-deps \
           --class-path "/workspace/services/${SERVICE}/build/install/${SERVICE}/lib/*" \
           "/workspace/services/${SERVICE}/build/install/${SERVICE}/lib/${SERVICE}"-*.jar 2>/dev/null || true) && \
         REQUIRED="java.base,java.logging,java.management,java.naming,java.net.http,java.sql,java.xml,java.instrument,jdk.crypto.ec,jdk.unsupported" && \
         ALL_MODS=$(printf '%s,%s\n' "${MODS}" "${REQUIRED}" | tr ',' '\n' | awk 'NF && !seen[$0]++' | paste -sd,) && \
         jlink --add-modules "${ALL_MODS}" \
           --strip-debug --no-man-pages --no-header-files --compress=zip-6 \
           --output /opt/java
     ```
   - In `migration.Dockerfile`, the builder stage compiles `:services:${SERVICE}:installDist` and `:infra:migration-runner:installDist`, computes `jdeps` over `/app/migration-lib/*` and `/app/lib/*` unioned with `java.base,java.logging,java.management,java.naming,java.sql,java.xml,jdk.crypto.ec`, and produces `/opt/java` via `jlink`.

3. **Java `@/app/main-class` Argfile Entrypoint**:
   - Because Distroless images contain no `/bin/sh`, Gradle's generated `/app/bin/<service>` POSIX shell wrapper cannot execute.
   - Instead, the builder stage writes `/app/main-class` as a JVM `@argfile` containing the classpath and exact service main class:
     ```text
     -cp
     /app/lib/*
     com.subhrodip.placementportal.<pkg>.Application
     ```
   - Notice: `-cp` and `/app/lib/*` plus the resolved `MAIN_CLASS` are written as line-delimited tokens in `/app/main-class` (owned by `65532:65532`, mode `0444`), and the runtime container uses:
     ```dockerfile
     ENTRYPOINT ["/opt/java/bin/java", "@/app/main-class"]
     ```
   - `migration.Dockerfile` uses direct exec-form JVM invocation (retaining parity with `MigrationRunner` contract):
     ```dockerfile
     ENTRYPOINT ["/opt/java/bin/java", "-cp", "/app/migration-lib/*:/app/lib/*", "com.subhrodip.placementportal.migration.MigrationRunner"]
     ```
   - Note: `infra/docker/service.Dockerfile` accepts `ARG SERVICE`, `ARG PORT`, and optional `ARG MAIN_CLASS`. When `MAIN_CLASS` is omitted (e.g., existing `infra/compose/docker-compose.yml` build args `{ SERVICE: ..., PORT: ... }`), the builder stage deterministically resolves `MAIN_CLASS` from the canonical 11-service lookup `case "${SERVICE}" in ...` (failing closed with `exit 1` on any unknown service), while `gateway.Dockerfile` and `platform-access.Dockerfile` hardcode their respective service, port (`8080`, `8081`), and `MAIN_CLASS` directly.

4. **Verified Service -> `MAIN_CLASS` -> Port -> Migration Mapping (All 11 Application Services)**:
   Verified directly against `infra/compose/docker-compose.yml`, `services/*/build.gradle.kts`, and `services/*/src/main/resources/application.yml`:

   | # | Service Name | Port | `MAIN_CLASS` | Migration Container (`migration.Dockerfile`) |
   |---|---|---|---|---|
   | 1 | `gateway-service` | `8080` | `com.subhrodip.placementportal.gateway.Application` | *(none)* |
   | 2 | `platform-access-service` | `8081` | `com.subhrodip.placementportal.access.Application` | `platform-access-migration` |
   | 3 | `admissions-student-service` | `8082` | `com.subhrodip.placementportal.admissions.Application` | `admissions-student-migration` |
   | 4 | `academics-attendance-service` | `8083` | `com.subhrodip.placementportal.academics.Application` | `academics-attendance-migration` |
   | 5 | `finance-service` | `8084` | `com.subhrodip.placementportal.finance.Application` | `finance-migration` |
   | 6 | `assessment-result-service` | `8085` | `com.subhrodip.placementportal.assessment.Application` | `assessment-result-migration` |
   | 7 | `communication-service` | `8086` | `com.subhrodip.placementportal.communication.Application` | `communication-migration` |
   | 8 | `document-service` | `8087` | `com.subhrodip.placementportal.document.Application` | `document-migration` |
   | 9 | `audit-service` | `8088` | `com.subhrodip.placementportal.audit.Application` | `audit-migration` |
   | 10 | `analytics-service` | `8089` | `com.subhrodip.placementportal.analytics.Application` | `analytics-migration` |
   | 11 | `admin-service` | `8090` | `com.subhrodip.placementportal.admin.Application` | `admin-migration` *(+ `admin-db-init`)* |

5. **Unified Shell-Less `Healthcheck.kt` (`:libs:healthcheck`)**:
   - **No `services/platform-runtime/.../Healthcheck.kt` and no `/app/healthcheck/platform-runtime.jar`**: Remove that redundant copy completely. Both JVM and Native containers share ONE single `Healthcheck.kt` implementation and test suite in `:libs:healthcheck`.
   - **Gradle Module & Conventions Wiring**:
     - Register `":libs:healthcheck"` in `settings.gradle.kts`.
     - Create `libs/healthcheck/build.gradle.kts` matching `libs/errors/build.gradle.kts`:
       ```kotlin
       plugins { id("erp.service-conventions") }

       dependencies {
           testImplementation(platform(libs.micronaut.bom))
           testImplementation(libs.junit.jupiter)
           testRuntimeOnly(libs.junit.platform.launcher)
       }
       ```
     - In `build-logic/src/main/kotlin/erp.service-conventions.gradle.kts`, wire `implementation(project(":libs:healthcheck"))` only when `plugins.hasPlugin("application") && project.path.startsWith(":services:")` (inside `plugins.withId("application")` or `afterEvaluate` guarded by `project.path.startsWith(":services:")`). Because `:infra:migration-runner` also applies the `application` plugin, the `:services:` path guard ensures `:infra:migration-runner` does not receive `healthcheck-*.jar`, while `portal_tools.checks.architecture` allows `:libs:*` dependencies (only forbidding `project(":services:...")`), so all 11 application services receive `healthcheck-*.jar` in `/app/lib/` cleanly with zero cross-service dependencies.
   - **Single Shared Implementation (`libs/healthcheck/src/main/kotlin/com/subhrodip/placementportal/health/Healthcheck.kt`)**:
     - Package `com.subhrodip.placementportal.health` (using imports only; no inline FQNs per `package_references.py`).
     - Uses `java.net.HttpURLConnection` (or `java.net.Socket` HTTP/1.1 `GET /api/v1/health`) over plain loopback `http://127.0.0.1:<port>/api/v1/health` with 3-second connect and read timeouts (`connectTimeout = 3_000`, `readTimeout = 3_000`), which is covered by minimal `java.base` and requires zero `java.net.http` or TLS/HTTPS GraalVM reflection metadata.
     - Exposes `Healthcheck.probe(defaultPort: Int? = null, args: Array<String> = emptyArray()): Int` and `@JvmStatic fun main(args: Array<String>)` (calling `exitProcess(probe(args = args))`):
       - Resolves port deterministically: `args.firstOrNull()` -> `System.getenv("MICRONAUT_SERVER_PORT")` -> `System.getenv("PORT")` -> `defaultPort`, validating an integer in `1..65535` (returning `1` if missing or invalid).
       - Returns `0` if and only if HTTP status `200`; returns `1` on any non-200 status, `IOException`, or `IllegalArgumentException`.
     - Unit-tested in a single shared test suite `libs/healthcheck/src/test/kotlin/com/subhrodip/placementportal/health/HealthcheckTest.kt` using an in-process `com.sun.net.httpserver.HttpServer` (200 -> 0, 503 -> 1, connection refused -> 1, timeout -> 1, invalid/missing port -> 1, CLI arg vs env var vs `defaultPort` precedence), satisfying `erp.service-conventions.gradle.kts` JaCoCo rules.
   - **Dockerfile & Compose `HEALTHCHECK`**:
     - In `service.Dockerfile`, `gateway.Dockerfile`, and `platform-access.Dockerfile`:
       ```dockerfile
       HEALTHCHECK --interval=10s --timeout=5s --retries=20 \
         CMD ["/opt/java/bin/java", "-cp", "/app/lib/*", "com.subhrodip.placementportal.health.Healthcheck"]
       ```
       Because Docker exec-form `CMD [...]` does not perform shell variable interpolation, `Healthcheck` reads `PORT` / `MICRONAUT_SERVER_PORT` from the container environment (`ENV PORT=8080` in `gateway.Dockerfile`, `ENV PORT=8081` in `platform-access.Dockerfile`, `ENV PORT=${PORT}` in `service.Dockerfile`) when no CLI arg is passed.
     - In `infra/compose/docker-compose.yml`, all 11 app services replace `test: [CMD-SHELL, "bash -c ..."]` with explicit port arguments:
       ```yaml
       test: ["CMD", "/opt/java/bin/java", "-cp", "/app/lib/*", "com.subhrodip.placementportal.health.Healthcheck", "8080"]
       ```
       (using each service's exact port `8080`..`8090` from the table above).

#### Alternatives Considered & Rationale

- **Alternative A: `gcr.io/distroless/java21-debian12:nonroot` or `eclipse-temurin:25-jre` stripped manually**: Rejected because Distroless does not ship a prebuilt Java 25 image (`java-base-debian12:nonroot` provides glibc/zlib/tzdata/CA certs for custom `jlink` runtimes), and manual JRE stripping leaves Debian package manager artifacts and shell utilities.
- **Alternative B: Putting `Healthcheck.kt` inside `:services:platform-runtime` and copying `/app/healthcheck/platform-runtime.jar` in Dockerfiles (plus a second `NativeHealthcheck` in `:libs:healthcheck`)**: Rejected because `portal_tools.checks.architecture` prohibits `project(":services:...")` dependencies, maintaining two healthcheck classes and test suites duplicates logic, and building an extra `:services:platform-runtime:jar` in Dockerfiles requires filtering out `*-sources.jar`. A single `:libs:healthcheck` library wired for `:services:*` `application` projects in `erp.service-conventions.gradle.kts` serves both JVM (`/app/lib/*`) and Native (`/app/service --healthcheck`) images with zero extra Dockerfile targets.
- **Alternative C: Shipping `curl` or `busybox` statically linked binary for healthchecks**: Rejected because introducing extra native binaries re-expands the container CVE surface and violates the shell-less/tool-less Distroless contract.

---

### Decision 2: `gcr.io/distroless/cc-debian12:nonroot` for `native-service.Dockerfile` and In-Binary `--healthcheck`

#### Technical Specification

1. **Minimal Native Runtime Image (`infra/docker/native-service.Dockerfile`)**:
   - Base image: `gcr.io/distroless/cc-debian12:nonroot@sha256:<pinned-digest>` (contains `glibc`, `libgcc`, `libstdc++`, `zlib`, CA certificates, and `nonroot` user `65532:65532`, with **no** JRE, `/bin/sh`, `bash`, or `coreutils`).
   - Build args & environment:
     ```dockerfile
     FROM gcr.io/distroless/cc-debian12:nonroot@sha256:<pinned-digest>
     ARG SERVICE
     ARG PORT
     ARG NATIVE_BINARY
     ENV SERVICE=${SERVICE} PORT=${PORT}
     WORKDIR /app
     COPY --chown=65532:65532 --chmod=0555 "${NATIVE_BINARY}" /app/service
     USER 65532:65532
     EXPOSE ${PORT}
     HEALTHCHECK --interval=5s --timeout=3s --retries=6 CMD ["/app/service", "--healthcheck"]
     ENTRYPOINT ["/app/service"]
     ```
   - Every native container places the binary deterministically at `/app/service` (removing `/app/bin/${SERVICE}` and `/bin/sh -c "exec /app/bin/$SERVICE"`). Notice that `JAVA_TOOL_OPTIONS` is intentionally **not** required on `native-service.Dockerfile` because no JVM runs in `cc-debian12:nonroot` (contrast with JVM images verified by `oci_artifact.py` and `docker_runtime.py`).

2. **Native `--healthcheck` Mode Before `Micronaut.run` (Shared `:libs:healthcheck`)**:
   - Each of the 11 application `Application.kt` entrypoints imports `com.subhrodip.placementportal.health.Healthcheck` from `:libs:healthcheck` and intercepts `"--healthcheck"` in `args` **before** calling `Micronaut.run(Application::class.java, *args)`:
     ```kotlin
     if (args.contains("--healthcheck")) {
         exitProcess(Healthcheck.probe(defaultPort = <SERVICE_DEFAULT_PORT>))
     }
     ```
   - Because `Healthcheck.probe(defaultPort)` (wired via `implementation(project(":libs:healthcheck"))` in `erp.service-conventions.gradle.kts` when `plugins.hasPlugin("application") && project.path.startsWith(":services:")`) uses `java.net.HttpURLConnection` (or `java.net.Socket`) with 3-second connect/read timeouts over plain loopback HTTP (`http://127.0.0.1:<port>/api/v1/health`), it is covered by minimal `java.base` and requires zero TLS/HTTPS or `java.net.http` GraalVM reflection metadata, and both JVM and Native containers share one single `Healthcheck.kt` implementation and unit test suite.
   - Because `kotlin_runtime_contracts.py` checks `Application.main` uses a block body (not `= Micronaut.run`), the pre-startup `if (args.contains("--healthcheck"))` branch preserves all existing Kotlin contract rules.
   - Under `portal_tools.delivery.native_container.verify_native_container`:
     - Starts the container with `--network none` and `--env PORT=8080 --env MICRONAUT_SERVER_PORT=8080` plus bounded non-secret offline configuration (`FLYWAY_ENABLED=false`, `FLYWAY_DATASOURCES_DEFAULT_ENABLED=false`, `READINESS_DEPENDENCIES_READY=false`, and `localhost`/synthetic non-secret placeholders for required Micronaut `@Value`/config properties such as `DATASOURCES_DEFAULT_URL`, `DATASOURCES_DEFAULT_USERNAME`, `DATASOURCES_DEFAULT_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, `PLATFORM_ACCESS_URL`, `AUDIT_SERVICE_URL`, `OTEL_EXPORTER_OTLP_ENDPOINT`, `MFA_ASSURANCE_SOURCE=synthetic-test-only`, and `MICRONAUT_SECURITY_TOKEN_JWT_*` pointing to `http://127.0.0.1:8180/...`), ensuring all 11 services bind Netty on `127.0.0.1:8080` under `--network none`, respond `200` on `/api/v1/health`, pass `HEALTHCHECK CMD ["/app/service", "--healthcheck"]` (`State.Health.Status == "healthy"`), and log zero `UnsupportedFeatureError` entries.
     - Note: in CI (`_reusable-ci.yml`), `docker build` passes `--build-arg PORT=<service-port>` (matching the 11-service port table) instead of hardcoding `PORT=8080` for all services, while `native_container.py` tests runtime override via `MICRONAUT_SERVER_PORT=8080` and `PORT=8080`.

#### Alternatives Considered & Rationale

- **Alternative A: `gcr.io/distroless/static-debian12:nonroot`**: Rejected because GraalVM Community Edition dynamically links `glibc` (`libc.so.6`, `libpthread`, `libdl`, `libz`) by default unless fully static `musl` compilation is configured. `cc-debian12:nonroot` matches GraalVM CE's standard dynamic `glibc` linkage on both `amd64` and `arm64`.
- **Alternative B: Retaining `HEALTHCHECK CMD kill -0 1` or shipping `busybox` `wget`**: `kill -0 1` only checks PID 1 liveness (not HTTP readiness or Netty event-loop health) and requires coreutils `kill` (`procps`/`coreutils`), which `distroless/cc-debian12` does not include. Handling `--healthcheck` inside `/app/service` proves real HTTP `200` readiness on `/api/v1/health` with zero additional binaries.

---

### Decision 3: Shell-Less Python Delivery & Matrix Tooling (`portal_tools.delivery` & `ci_delivery_matrix.py`)

#### Technical Specification

Because Distroless runtime images contain no `/bin/sh`, `find`, `test`, or `sha256sum`, every delivery verification script that previously spawned `/bin/sh` inside containers is refactored to inspect OCI metadata and exported container tar archives from the host Python process:

1. **`tools/src/portal_tools/delivery/oci_artifact.py`**:
   - `validate_oci_config(image: str, service: str, config: Any, *, native: bool = False)`:
     - Enforces `config.get("User") == "65532:65532"`.
     - For JVM images (`native == False`), requires `JAVA_TOOL_OPTIONS=` in `config.get("Env")`. (For Native Distroless images, `JAVA_TOOL_OPTIONS` is not required; if inspected separately, `native=True` or `validate_native_oci_config` skips the JVM env check.)
     - Inspects `Entrypoint` as a JSON list (exec-form) and **rejects** `/bin/sh`, `sh -c`, or `bash` anywhere in `Entrypoint`:
       - If `service.endswith("-migration")`: requires `Entrypoint[0] == "/opt/java/bin/java"` (or `java` path in `/opt/java`) and `"com.subhrodip.placementportal.migration.MigrationRunner"` in `Entrypoint`, with `-cp` containing `/app/migration-lib/*:/app/lib/*`.
       - If an application JVM service: requires `Entrypoint == ["/opt/java/bin/java", "@/app/main-class"]` and requires `Healthcheck.Test` to be a list starting with `"CMD"` (explicitly rejecting `"CMD-SHELL"`), invoking `/opt/java/bin/java`, `-cp`, `/app/lib/*`, and `com.subhrodip.placementportal.health.Healthcheck`.
       - If a Native Distroless image (`--native` flag / `native=True`): requires `Entrypoint == ["/app/service"]` and `Healthcheck.Test == ["CMD", "/app/service", "--healthcheck"]`.
   - `verify_oci_artifact(image: str, service: str, *, native: bool = False)`:
     - Replaces `docker run --rm --entrypoint /bin/sh image -c "test -x /app/bin/..."` with host-side tar member inspection via a shared helper (`inspect_image_tar_members` in `portal_tools.delivery._common`):
       - Executes `docker create <image>` (recording container ID), runs `docker export <cid>` streaming into Python `tarfile.open(fileobj=..., mode="r|")` in a `try ... finally: docker rm -f <cid>` block, and verifies:
         - For JVM application services: `opt/java/bin/java` exists and is executable (`mode & 0o111`), `app/main-class` is a non-empty regular file containing the expected `MAIN_CLASS`, `app/lib/healthcheck-*.jar` is present and non-empty, and `app/lib/*.jar` contains the service JAR and dependency JARs with valid SHA-256 digests computed in Python (`hashlib.sha256`).
         - For migration images: `opt/java/bin/java` is executable, `app/migration-lib/migration-runner*.jar` is non-empty, and `app/lib/*.jar` contains non-empty JARs.
         - For native images: `app/service` exists as a regular file with executable bits (`0o555` / `mode & 0o111`) and `opt/java` / `bin/sh` / `usr/bin/bash` are **absent**.

2. **`tools/src/portal_tools/delivery/docker_package.py`**:
   - `verify_docker_package(...)` iterates over all `build`-configured services in resolved Compose JSON:
     - **Distroless app services & `*-migration` services**: Never invoke `docker run --entrypoint /bin/sh`. Instead, call the host-side `docker create` + `docker export` archive inspector (`inspect_distroless_archive(image, service)`), validating:
       - Presence, non-zero size, and SHA-256 hex digest (`^[a-f0-9]{64}$`) of every JAR under `app/lib/` (and `app/migration-lib/` for migrations).
       - Presence and executable mode of `opt/java/bin/java`.
       - For app services: `app/main-class` non-empty and referencing `com.subhrodip.placementportal.` + `app/lib/healthcheck-*.jar` present and non-empty.
       - Negative shell check: fails closed if `bin/sh` or `bin/bash` exists inside the exported tar archive of any app or migration Distroless image.
     - **Infrastructure init containers (`postgres`, `admin-db-init`, `kafka-init`, `minio-init`)**: Retain their existing `python3` + `/opt/portal-infra/{postgres,kafka,minio}_init.py` verification (via `docker run --rm --entrypoint /bin/sh` since they remain pinned Debian/Alpine upstream images per Decision 8, or tar + `python3 --version` check).

3. **`tools/src/portal_tools/delivery/docker_runtime.py`**:
   - `validate_runtime_container(service: str, container: Any)` updates the user check from `"10001:10001"` to `"65532:65532"`, enforces `State.Running == True`, `State.Health.Status == "healthy"`, `HostConfig.ReadonlyRootfs is True`, `"ALL" in CapDrop`, `"no-new-privileges:true" in SecurityOpt`, `JAVA_TOOL_OPTIONS=` in `Config.Env`, and requires `Config.Healthcheck.Test` to be a non-empty list with `Test[0] == "CMD"` (rejecting `CMD-SHELL`).

4. **`tools/src/portal_tools/delivery/native_container.py`**:
   - `verify_native_container(image: str, container: str, ...)` validates `docker image inspect` metadata first (`User == "65532:65532"`, `Entrypoint == ["/app/service"]`, `Healthcheck.Test == ["CMD", "/app/service", "--healthcheck"]`), starts the container with `--network none` and `--env PORT=8080 --env MICRONAUT_SERVER_PORT=8080` plus synthetic non-secret offline config env vars so Netty binds `/api/v1/health`, polls until `State.Status == "running"` and `State.Health.Status == "healthy"`, verifies logs contain zero `UnsupportedFeatureError` occurrences, and removes the temporary container in `finally`.

5. **`tools/src/portal_tools/checks/ci_delivery_matrix.py` and `tools/tests/`**:
   - `ci_delivery_matrix.py` is updated to validate the modular workflow files instead of the legacy monolithic `ci.yml` alone:
     - Inspects `.github/workflows/_reusable-ci.yml`, `.github/workflows/ci-pr.yml`, `.github/workflows/ci-branch.yml`, `.github/workflows/release-promote.yml`, `.github/workflows/codeql.yml`, `.github/workflows/sonar-fork.yml`, `infra/compose/docker-compose.yml`, and the Distroless Dockerfiles (`service.Dockerfile`, `gateway.Dockerfile`, `platform-access.Dockerfile`, `migration.Dockerfile`, `native-service.Dockerfile`).
     - Verifies:
       - `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'` across workflows.
       - All 11 `APP_SERVICES` and all 10 `*-migration` services are present in the JVM Distroless build matrix and all 11 `APP_SERVICES` are present in the Native `arch: [amd64, arm64]` matrix (`ubuntu-24.04` / `ubuntu-24.04-arm`, `max-parallel: 1`, `timeout-minutes: 45`).
       - All Distroless Dockerfiles pin `@sha256:` digests on `gcr.io/distroless/java-base-debian12:nonroot` or `gcr.io/distroless/cc-debian12:nonroot`, set `USER 65532:65532`, omit `/bin/sh` / `CMD-SHELL` / `10001:10001`, and define exec-form `ENTRYPOINT` and `HEALTHCHECK`.
       - `native-service.Dockerfile` includes `COPY ... "${NATIVE_BINARY}" /app/service`, `ENTRYPOINT ["/app/service"]`, and `HEALTHCHECK --interval=5s --timeout=3s --retries=6 CMD ["/app/service", "--healthcheck"]`.
       - `ci-branch.yml` + `_reusable-ci.yml` publish only `APP_SERVICES` native images to `ghcr.io/ohbus/placement-portal-<service>` (`sha-<short>` and `qa`), while `ci-pr.yml` sets `publish_ghcr: false`.
       - `release-promote.yml` triggers on `release: [published]`, uses `docker buildx imagetools create`, and enforces `environment: production`.
   - Update `tools/tests/test_delivery_artifacts.py` and `tools/tests/test_checks_ported.py` (including negative tests for `USER 10001:10001`, `CMD-SHELL`, `/bin/sh` presence in tar archives, and missing workflow gates).

#### Alternatives Considered & Rationale

- **Alternative A: Mounting a static `busybox` binary at test time via `-v` in `docker_package.py`**: Rejected because mounting host binaries into containers is fragile across macOS/Linux Docker Desktop VM boundaries, cannot verify Distroless absence of shells cleanly, and fails in rootless/remote Docker daemon setups. Streaming `docker export` through Python's standard `tarfile` and `hashlib` modules is 100% portable, faster (no container process spawn), and verifies exact image filesystem contents including rejecting hidden shells.

---

### Decision 4: Strict GHCR vs. GitHub Actions Run Artifacts Split, Multi-Arch Assembly, and Digest-Only Promotion

#### Artifact & Registry Matrix

| Artifact Type | Built On PR (`ci-pr.yml`) | Built On Branch / `master` (`ci-branch.yml`) | Built On Release (`release-promote.yml`) | Run Artifact Upload & Attestation (`actions/upload-artifact@v4` + `actions/attest-build-provenance@v4`) | Pushed to GHCR (`ghcr.io/ohbus/placement-portal-<service>`) |
|---|---|---|---|---|---|
| **Multi-arch Native Distroless OCI Images** (`linux/amd64` + `linux/arm64`, 11 app services) | Yes (`amd64` + `arm64` tested & exported) | Yes (`amd64` + `arm64` pushed by digest, merged to `sha-<short>` 12-char & `qa`) | **No rebuild** (re-tags verified `sha-<short>` digest to `vX.Y.Z`, `vX.Y`, `latest`) | Uploaded on **all** runs (`.tar.zst`); attested on `ci-branch.yml`, `ci.yml`, and **same-repo** `ci-pr.yml` (`enable_attestations == true`); **fork PRs upload without attestation**; GHCR multi-arch index attested on `master` | **YES — ONLY artifact class pushed to GHCR** |
| **JVM Distroless OCI Image Archives** (11 app services + 10 migration runners) | Yes | Yes | No | Uploaded on **all** runs (`.tar.zst` + inspect JSON); attested when `enable_attestations == true` (omitted on fork PRs) | **No** |
| **GraalVM Native Executables + `.sha256`** (11 app services x `amd64`/`arm64`) | Yes | Yes | No | Uploaded on **all** runs (`native-<service>-<arch>`); attested when `enable_attestations == true` (omitted on fork PRs) | **No** |
| **Java/Kotlin JARs & `installDist` Archives** (11 app services, `libs:errors`, `libs:healthcheck`, `platform-runtime`, `migration-runner`) | Yes | Yes | No | Uploaded on **all** runs (`build/package-evidence/` + service JARs/zips); attested when `enable_attestations == true` (omitted on fork PRs) | **No** |
| **Admin UI Frontend Bundle** (`services/admin-service/frontend`) | Yes (build & checkout cleanliness check) | Yes | No | Uploaded on **all** runs (dist bundle); attested when `enable_attestations == true` (omitted on fork PRs) | **No** |
| **CycloneDX SBOMs** (Gradle `org.cyclonedx.bom` + Trivy repo & OCI SBOMs) | Yes | Yes | Yes (release manifest attached to GitHub Release) | Uploaded on **all** runs; attested when `enable_attestations == true` (omitted on fork PRs); attached to Release on `release: published` | **No** *(attached as SBOM attestation on multi-arch native images via `actions/attest-sbom` / provenance)* |
| **JUnit XML & JaCoCo XML/HTML Reports** | Yes | Yes | No | Uploaded on **all** runs (`sonar-fork-artifacts` also stages JaCoCo XML + `.class` + static PR sources on fork PRs) | **No** |
| **SARIF Security Reports** (Trivy FS, Trivy OCI, CodeQL) | Yes | Yes | No | Uploaded as run artifacts on **all** runs; uploaded to GitHub Code Scanning on branches & same-repo PRs (`head.repo.fork == false`) | **No** |

#### Multi-Arch Native Assembly (`_reusable-ci.yml` / `ci-branch.yml`)

1. **Per-Architecture Build & Verification (`ubuntu-24.04` for `amd64`, `ubuntu-24.04-arm` for `arm64`)**:
   - Each `(service, arch)` matrix leg compiles `./gradlew ":services:${SERVICE}:nativeCompile" --no-daemon`, validates ELF headers (`native_artifact`), builds `infra/docker/native-service.Dockerfile` with `--platform linux/${ARCH}`, validates `oci_artifact --native` and `native_container` (`--network none`), runs `aquasecurity/trivy-action` (SARIF + CycloneDX SBOM), exports the OCI image archive (`docker save | zstd`), runs `actions/attest-build-provenance@v4` on the binary + OCI archive **only when `inputs.enable_attestations == true`**, and uploads run artifacts (`actions/upload-artifact@v4`).
   - When `inputs.publish_ghcr == true` (only on `ci-branch.yml` `push` to `master`, never on PRs):
     - Authenticates to `ghcr.io` with `docker/login-action@v3` (`registry: ghcr.io`, `username: ${{ github.actor }}`, `password: ${{ secrets.GITHUB_TOKEN }}`).
     - Pushes the architecture-specific image by digest using `docker buildx build --push --metadata-file` (or `docker push` by digest), extracts the immutable `amd64`/`arm64` manifest digest (`^sha256:[a-f0-9]{64}$`), writes a JSON payload (`{"service": "${SERVICE}", "arch": "${ARCH}", "digest": "sha256:..."}`), and uploads it as a per-leg workflow artifact named `ghcr-digest-${SERVICE}-${ARCH}` (`if-no-files-found: error`) — replacing matrix `outputs`, which cannot carry 22 distinct per-leg digests safely in GitHub Actions.
2. **Multi-Arch OCI Index Creation (`publish-native-multiarch` job in `ci-branch.yml`, `needs` on the `_reusable-ci.yml` caller job)**:
   - Runs on `ubuntu-24.04` with `packages: write`, `id-token: write`, `attestations: write`, `contents: read`, deriving `SHORT_SHA="${GITHUB_SHA:0:12}"` (exact 12-character commit prefix).
   - Downloads all `ghcr-digest-*` artifacts via `actions/download-artifact@v4` (`pattern: ghcr-digest-*`), then validates **fail-closed** that all 22 expected `(11 services x 2 arches: amd64, arm64)` digest files are present, contain matching `service` and `arch` metadata, and carry valid `sha256:[a-f0-9]{64}` digests (exiting non-zero before creating any index if any leg is missing, duplicated, or malformed).
   - For each of the 11 services, executes:
     ```bash
     docker buildx imagetools create \
       --tag "ghcr.io/ohbus/placement-portal-${SERVICE}:sha-${SHORT_SHA}" \
       --tag "ghcr.io/ohbus/placement-portal-${SERVICE}:qa" \
       "ghcr.io/ohbus/placement-portal-${SERVICE}@${AMD64_DIGEST}" \
       "ghcr.io/ohbus/placement-portal-${SERVICE}@${ARM64_DIGEST}"
     ```
   - Extracts the resulting multi-arch OCI index digest (`INDEX_DIGEST`) via `docker buildx imagetools inspect --format '{{json .Manifest}}'` (or `--raw` + `sha256sum`) and attests the OCI image index with `actions/attest-build-provenance@v4` (`subject-name: ghcr.io/ohbus/placement-portal-${SERVICE}`, `subject-digest: ${INDEX_DIGEST}`, `push-to-registry: true`) and SBOM attestation (`actions/attest-sbom@v2` or CycloneDX SBOM attachment).
   - Writes a machine-readable `ghcr-native-digests.json` artifact mapping each of the 11 services to its `sha-<short>` multi-arch index digest.

#### Digest-Only Release Promotion (`release-promote.yml`)

- **Trigger**: `on: release: types: [published]` (with tag validation requiring strict SemVer `^v([0-9]+)\.([0-9]+)\.([0-9]+)$` — rejecting pre-release/malformed tags fail-closed).
- **Permissions**: `contents: write` (to attach Release assets), `packages: write` (to push OCI index tags), `attestations: read`, `id-token: write`.
- **Execution (`promote-digests` job)**:
  1. Checks out the repository via `actions/checkout@v4` with `fetch-depth: 0` so full tag and commit history is available locally, resolves the target commit SHA of the release tag (`COMMIT_SHA=$(git rev-list -n 1 "${GITHUB_REF_NAME}")`), and derives the exact 12-character commit prefix `SHORT_SHA="${COMMIT_SHA:0:12}"` (matching `SHORT_SHA="${GITHUB_SHA:0:12}"` in `ci-branch.yml`).
  2. Logs into `ghcr.io` with `GITHUB_TOKEN`.
  3. For **all 11 application services** (iterated strictly from `APP_SERVICES` / fail-closed check):
     - Resolves `ghcr.io/ohbus/placement-portal-${SERVICE}:sha-${SHORT_SHA}` via `docker buildx imagetools inspect` and extracts the immutable multi-arch `sha256:<digest>` (failing closed if missing or not a multi-arch OCI index covering both `linux/amd64` and `linux/arm64`).
     - Verifies provenance attestation using `gh attestation verify "oci://ghcr.io/ohbus/placement-portal-${SERVICE}@${INDEX_DIGEST}" --owner ohbus` (failing closed if attestation is missing or invalid).
  4. Only after **all 11** services pass digest + attestation verification, promotes each verified digest **without rebuilding** using `docker buildx imagetools create`:
     ```bash
     docker buildx imagetools create \
       --tag "ghcr.io/ohbus/placement-portal-${SERVICE}:v${MAJOR}.${MINOR}.${PATCH}" \
       --tag "ghcr.io/ohbus/placement-portal-${SERVICE}:v${MAJOR}.${MINOR}" \
       --tag "ghcr.io/ohbus/placement-portal-${SERVICE}:latest" \
       "ghcr.io/ohbus/placement-portal-${SERVICE}@${INDEX_DIGEST}"
     ```
  5. Downloads the CycloneDX SBOM artifacts from the originating `ci-branch.yml` workflow run for `COMMIT_SHA`, generates `release-manifest-${TAG}.json` + `release-checksums-${TAG}.sha256` + bundled CycloneDX SBOM archive, and uploads them to the GitHub Release via `gh release upload`.
  6. Triggers `deploy-production` (`needs: promote-digests`, `environment: production`).

#### Alternatives Considered & Rationale

- **Alternative A: Using QEMU (`docker/setup-qemu-action`) on a single `ubuntu-24.04` runner for `arm64` GraalVM `nativeCompile`**: Rejected because GraalVM `native-image` under QEMU user-mode emulation frequently OOMs or times out (3x-10x slowdown). Dedicated `ubuntu-24.04` (`amd64`) and `ubuntu-24.04-arm` (`arm64`) runners compile natively at full speed and assemble cleanly via `docker buildx imagetools create`.
- **Alternative B: Pushing JVM images and migration images to GHCR alongside Native images**: Rejected to enforce a single minimal, hardened Distroless Native production artifact per service on GHCR while still preserving full JVM and migration OCI `.tar.zst` archives as attested GitHub Actions run artifacts for audit, local debugging, and reproducibility.

---

### Decision 5: GitHub Environments (`qa`, `production`) Gating and Fail-Closed Hooks

#### Technical Specification

1. **Environment Topology**:
   - `deploy-qa` in `.github/workflows/ci-branch.yml` targets `environment: qa` (`needs: [publish-native-multiarch]`, running only on `push` to `master`).
   - `deploy-production` in `.github/workflows/release-promote.yml` targets `environment: production` (`needs: [promote-digests]`), requiring manual reviewer approval configured on the GitHub `production` Environment protection rules.
2. **Explicit Enable Toggle + Fail-Closed Contract**:
   - Both jobs execute an explicit readiness and verification gate driven by GitHub Environment/Repository variables (`vars.QA_DEPLOY_ENABLED` and `vars.PROD_DEPLOY_ENABLED`):
     - **Case A — Disabled / Unprovisioned (`vars.QA_DEPLOY_ENABLED != 'true'` or `vars.PROD_DEPLOY_ENABLED != 'true'`)**:
       - The job **does not** attempt any cluster mutation.
       - It still verifies that the upstream multi-arch digest map (`ghcr-native-digests.json` / `release-manifest-<tag>.json`) is non-empty and covers all 11 application services, writes the verified `ghcr.io/ohbus/placement-portal-<service>@sha256:<digest>` digest table and readiness status (`SKIPPED_DISABLED`) to `$GITHUB_STEP_SUMMARY`, and exits `0` so CI/release pipelines do not fail when no live cluster is attached.
     - **Case B — Enabled (`vars.QA_DEPLOY_ENABLED == 'true'` or `vars.PROD_DEPLOY_ENABLED == 'true'`)**:
       - The hook **fails closed** (exits non-zero before touching any remote cluster) if any of the following are missing, empty, or invalid:
         - Required target host/cluster endpoint variable (`vars.QA_DEPLOY_TARGET` / `vars.PROD_DEPLOY_TARGET`).
         - Required deployment credential secret (`secrets.QA_DEPLOY_CREDENTIALS` / `secrets.PROD_DEPLOY_CREDENTIALS`).
         - Verified immutable `@sha256:` multi-arch digest for every one of the 11 application services.
         - `gh attestation verify` provenance check against `--owner ohbus` for every target `@sha256:` image digest.
       - Never falls back to mutable tags (`:qa`, `:latest`), default/empty credentials, or skipped signature verification.

#### Alternatives Considered & Rationale

- **Alternative A: Hard-failing CI whenever `QA_DEPLOY_ENABLED` is unset**: Rejected because repository CI must remain green on `master` pushes before external cluster secrets are provisioned, while still enforcing strict fail-closed validation the moment deployment is enabled (`== 'true'`).
- **Alternative B: Silently no-oping with `if: vars.QA_DEPLOY_ENABLED == 'true'` at job level**: Rejected because skipping the job altogether bypasses `environment: production` approval audit logging and omits the verified digest readiness record from the workflow run summary.

---

### Decision 6: Gradle CycloneDX (`org.cyclonedx.bom`) & SonarCloud (`org.sonarqube`) Configuration

#### Technical Specification

1. **Version Catalog (`gradle/libs.versions.toml`)**:
   - Add pinned plugin entries under `[plugins]`:
     - `cyclonedx-bom = { id = "org.cyclonedx.bom", version.ref = "cyclonedx-bom" }` — pinned to a verified Gradle `9.9.1`-compatible release (e.g., `3.x` / verified via `./gradlew cyclonedxBom --no-daemon` against `gradle = "9.9.1"`).
     - `sonarqube = { id = "org.sonarqube", version.ref = "sonarqube" }` — pinned to a verified Gradle `9.9.1`-compatible release (e.g., `6.x` / verified via `./gradlew sonar --dry-run` against `gradle = "9.9.1"`).
2. **Root `build.gradle.kts` & Subproject Application**:
   - Apply `org.sonarqube` at the root project and apply `org.cyclonedx.bom` cleanly across **both** the root project and subprojects (`subprojects { apply(plugin = "org.cyclonedx.bom") }` or via `erp.service-conventions.gradle.kts` + root `build.gradle.kts`):
     ```kotlin
     plugins {
         id("erp.service-conventions") apply false
         alias(libs.plugins.cyclonedx.bom)
         alias(libs.plugins.sonarqube)
     }

     subprojects {
         apply(plugin = "erp.service-conventions")
         apply(plugin = "org.cyclonedx.bom")
     }
     ```
     - **Why both root and subprojects**: The root project in `placement-portal-backend` declares no `java`/`kotlin` dependency configurations (`runtimeClasspath` lives on `services/*`, `libs/*`, and `infra/migration-runner`). Applying `org.cyclonedx.bom` only to the root project produces an **empty root BOM**; applying it across subprojects and root per CycloneDX Gradle plugin 2.x/3.x conventions ensures per-subproject resolution (`cyclonedxDirectBom` / subproject configurations) feeds into the root aggregate task (`cyclonedxBom`), writing non-empty `build/reports/cyclonedx/bom.json` (and `bom.xml`) capturing dependencies across all 11 services, libraries, and `migration-runner` (with `includeConfigs` covering `runtimeClasspath`, license/PURL/SHA-256 hashes, and CI asserting `bom.json` has non-empty `components` and `dependencies`, while retaining `portal_tools.delivery.package_artifacts` compatibility for `make package-smoke`).
   - Configure `sonar` with the exact required identity properties, host URL, JaCoCo XML report collection, and exclusions:
     ```kotlin
     val jacocoReportPaths = subprojects.map { sub ->
         sub.layout.buildDirectory.file("reports/jacoco/test/jacocoTestReport.xml").get().asFile.absolutePath
     }

     sonar {
         properties {
             property("sonar.projectKey", "ohbus_placement-portal-backend")
             property("sonar.organization", "ohbus")
             property("sonar.host.url", "https://sonarcloud.io")
             property("sonar.coverage.jacoco.xmlReportPaths", jacocoReportPaths.joinToString(","))
             property(
                 "sonar.exclusions",
                 listOf(
                     "**/generated/**",
                     "**/*_Factory*",
                     "**/Application.kt",
                     "**/Application.class",
                     "**/*\$Generated*",
                     "**/dto/**",
                     "services/admin-service/frontend/dist/**",
                     "services/admin-service/frontend/node_modules/**",
                 ).joinToString(","),
             )
             property(
                 "sonar.coverage.exclusions",
                 listOf(
                     "**/generated/**",
                     "**/*_Factory*",
                     "**/Application.kt",
                     "**/*Dto.kt",
                     "**/*DTO.kt",
                     "**/*Request.kt",
                     "**/*Response.kt",
                     "**/*Event.kt",
                     "**/*Record.kt",
                 ).joinToString(","),
             )
         }
     }
     ```
   - Note on `erp.service-conventions.gradle.kts`: JaCoCo XML reports (`jacocoTestReport.xml`) are already enabled for every source-bearing subproject via `reports { xml.required.set(true) }`, and `jacocoTestReport` excludes `**/Application.class`, `**/*_Factory.class`, `**/*$Generated*.class`, and `**/generated/**`. CI invokes `./gradlew jacocoTestReport --no-daemon` (alongside `test`) before running `sonar` so all subproject `jacocoTestReport.xml` files exist and are fresh.

#### Alternatives Considered & Rationale

- **Alternative A: Replacing `portal_tools.delivery.package_artifacts` completely**: Rejected for backward compatibility with `make package` / `make package-smoke`; instead, Gradle `org.cyclonedx.bom` produces authoritative per-build CycloneDX SBOMs for CI/Sonar/security artifacts while `make package-smoke` continues validating `build/package-evidence/checksums.sha256` and `bom.json`.
- **Alternative B: Running `sonar-scanner` CLI without Gradle `org.sonarqube` on same-repo builds**: Rejected because Gradle's `org.sonarqube` plugin automatically resolves Java 25 / Kotlin 2.4 classpaths, source sets, KSP generated exclusions, and subproject `jacocoTestReport.xml` mappings accurately. (`sonar-fork.yml` uses `sonar-fork-artifacts` containing static regular PR source files from `services/*/src/**`, `libs/*/src/**`, and `infra/migration-runner/src/**`, compiled `.class` bytecode, `jacocoTestReport.xml`, and PR metadata—validated entry-by-entry in Python against symlinks, hardlinks, special files, absolute paths, and `..` traversal and overlaid cleanly onto the trusted `master` checkout workspace—plus `sonar-scanner` CLI with `-Dsonar.projectBaseDir` and dynamically resolved comma-separated `-Dsonar.*` directory/report paths precisely because untrusted fork Gradle/npm/Python builds must never run with `SONAR_TOKEN`.)

---

### Decision 7: Modular Workflows, Security Scanning, Dependabot, Node 24, Caching, and Fork-Safe `sonar-fork.yml`

#### Workflow & Automation Inventory

1. **`.github/workflows/_reusable-ci.yml`** (`workflow_call`):
   - Inputs: `publish_ghcr` (`boolean`, default `false`), `enable_attestations` (`boolean`, default `false`), `run_sonar` (`boolean`, default `false`), `pr_number` (`string`, default `""`).
   - Global env: `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'`, `GRADLE_OPTS: -Dorg.gradle.parallel=false -Dorg.gradle.workers.max=1 -Djunit.jupiter.execution.parallel.enabled=false`.
   - Jobs:
     - `contract-and-structure`: `checkout`, `astral-sh/setup-uv@v5` (`enable-cache: true`, `cache-dependency-glob: "tools/uv.lock"`), `gradle/actions/setup-gradle@v4` + `actions/setup-java@v4` (`temurin` 25), `actions/setup-node@v4` (`22` for OpenSpec CLI `@fission-ai/openspec@1.15.0`), `ci_delivery_matrix`, `uv lock --check`, `ruff check`, `pytest tools/tests/`, `make ci`.
     - `gradle-build-sbom-sonar`: builds JARs, `installDist` archives, `jacocoTestReport`, `cyclonedxBom` (verifying non-empty `build/reports/cyclonedx/bom.json`), `make package-smoke`, runs `aquasecurity/trivy-action` (`fs` scan -> SARIF + CycloneDX SBOM), gates the SonarCloud step with `if: inputs.run_sonar` (never referencing `secrets.*` in an `if:` expression so `actionlint` and GitHub Actions workflow parsing pass cleanly), binds `SONAR_TOKEN: ${{ secrets.SONAR_TOKEN }}` in step `env:`, and checks `[ -n "${SONAR_TOKEN:-}" ]` inside the `run:` shell script before executing `./gradlew sonar --no-daemon` (skipping cleanly when the token is unset, with `~/.sonar/cache` cached via `actions/cache@v4`), runs `actions/attest-build-provenance@v4` on JARs/`installDist`/SBOMs **only when `inputs.enable_attestations == true`**, and uploads JARs, `installDist`, SBOMs, JUnit XML, JaCoCo XML/HTML, and Trivy SARIF as workflow run artifacts (`if: always()` for reports, `if-no-files-found: error` for build outputs). When running on a fork PR (`github.event_name == 'pull_request' && github.event.pull_request.head.repo.fork == true`), also packages and uploads the `sonar-fork-artifacts` archive containing static regular PR source files (`services/*/src/**`, `libs/*/src/**`, `infra/migration-runner/src/**`), compiled `.class` bytecode (`services/*/build/classes/**`, `libs/*/build/classes/**`, `infra/migration-runner/build/classes/**`), `jacocoTestReport.xml` (`services/*/build/reports/jacoco/test/jacocoTestReport.xml`, `libs/*/build/reports/jacoco/test/jacocoTestReport.xml`, `infra/migration-runner/build/reports/jacoco/test/jacocoTestReport.xml`), and PR metadata JSON (`pr_number`, `head_sha`, `head_ref`, `base_ref`) — excluding Gradle/npm/Python build scripts.
     - `jvm-distroless-oci`: builds all 11 app services + 10 migration runners + `admin-ui` using Docker Buildx (`docker/setup-buildx-action@v3`) with BuildKit GHA cache (`cache-from: type=gha`, `cache-to: type=gha,mode=max`), verifies `oci_artifact` + `docker_package` (via `docker export`), scans each Distroless OCI image with `aquasecurity/trivy-action` (SARIF + CycloneDX SBOM), exports `.tar.zst` archives, runs `actions/attest-build-provenance@v4` **only when `inputs.enable_attestations == true`**, and uploads OCI archives + SBOMs + SARIF as run artifacts (never pushes to GHCR).
     - `native-distroless-oci`: `strategy.matrix` over all 11 `APP_SERVICES` x `[amd64, arm64]` (`ubuntu-24.04` / `ubuntu-24.04-arm`, `max-parallel: 1`, `timeout-minutes: 45`), compiles `:services:<svc>:nativeCompile`, verifies `native_artifact`, packages `infra/docker/native-service.Dockerfile` with `--platform` and `--build-arg PORT=<service-port>` + BuildKit `type=gha` cache, verifies `oci_artifact --native` and `native_container` (`--network none`), runs `aquasecurity/trivy-action` on the Native Distroless OCI image (SARIF + CycloneDX SBOM), exports `.tar.zst` + binary + `.sha256`, runs `actions/attest-build-provenance@v4` **only when `inputs.enable_attestations == true`**, uploads run artifacts, and if `inputs.publish_ghcr == true`, pushes the per-arch image by digest to `ghcr.io/ohbus/placement-portal-<service>` and uploads a per-leg digest artifact `ghcr-digest-${SERVICE}-${ARCH}` containing `service`, `arch`, and `digest` (`sha256:...`).
     - `recovery-evidence` and `full-verification`: wait on `contract-and-structure`, `jvm-distroless-oci`, and `native-distroless-oci`, execute `TESTCONTAINERS_ENABLED=true make recovery-evidence` and `make full-verification`, and verify clean checkout.
2. **`.github/workflows/ci-pr.yml`** (`on: pull_request`):
   - `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'`.
   - Permissions: `contents: read`, `security-events: write`, `id-token: write`, `attestations: write` (GitHub automatically downgrades fork PR tokens to read-only and blocks OIDC `id-token` minting; workflow steps explicitly gate SARIF upload and provenance attestation on `github.event.pull_request.head.repo.fork == false` while still uploading SARIF and build outputs as workflow run artifacts).
   - Runs `dependency-review` job (`actions/dependency-review-action@v4` with `fail-on-severity: high`, `if: github.event_name == 'pull_request'`).
   - Calls `_reusable-ci.yml` with `publish_ghcr: false`, `enable_attestations: ${{ github.event.pull_request.head.repo.fork == false }}`, and `run_sonar: ${{ github.event.pull_request.head.repo.fork == false }}` (passing `secrets.SONAR_TOKEN` only when non-fork; fork PRs do not receive `SONAR_TOKEN`).
3. **`.github/workflows/ci-branch.yml`** (`on: push: branches: [master, main]`):
   - `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'`.
   - Permissions: `contents: read`, `packages: write`, `attestations: write`, `id-token: write`, `security-events: write`.
   - Calls `_reusable-ci.yml` with `publish_ghcr: true`, `enable_attestations: true`, `run_sonar: true`.
   - Runs `publish-native-multiarch` (only when `github.ref == 'refs/heads/master'`) using `SHORT_SHA="${GITHUB_SHA:0:12}"`: downloads all `ghcr-digest-*` artifacts, fails closed unless all 22 `(11 services x 2 arches)` digests are present and valid `sha256:...`, assembles the 11 multi-arch OCI indexes (`sha-${SHORT_SHA}` and `qa`) via `docker buildx imagetools create`, and attests them.
   - Runs `deploy-qa` (`environment: qa`, gated per Decision 5).
4. **`.github/workflows/ci.yml`** (`on: workflow_dispatch`):
   - Permissions: `contents: read`, `id-token: write`, `attestations: write`.
   - Thin manual dispatch entrypoint (`workflow_dispatch`) invoking `_reusable-ci.yml` (`publish_ghcr: false`, `enable_attestations: true`) so `ci.yml` remains available for manual verification runs without duplicating PR/branch triggers.
5. **`.github/workflows/release-promote.yml`** (`on: release: types: [published]`):
   - Checks out with `actions/checkout@v4` (`fetch-depth: 0`), resolves `COMMIT_SHA=$(git rev-list -n 1 "${GITHUB_REF_NAME}")` and `SHORT_SHA="${COMMIT_SHA:0:12}"`, performs digest-only promotion + Release manifest attachment + `deploy-production` (`environment: production`).
6. **`.github/workflows/codeql.yml`** (`on: push: [master]`, `pull_request`, `schedule: cron`):
   - `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: 'true'`.
   - Matrix over `language: [java-kotlin, python, javascript-typescript, actions]`, running `github/codeql-action/init@v3`, build (`./gradlew assemble` for `java-kotlin`), and `github/codeql-action/analyze@v3` uploading SARIF to GitHub Code Scanning.
7. **`.github/workflows/sonar-fork.yml`** (`on: workflow_run: workflows: ["CI Pull Request"]`, `types: [completed]`):
   - **Trust-Boundary Isolation Design**:
     - Triggers only when `github.event.workflow_run.event == 'pull_request'`, `conclusion == 'success'`, and the PR originates from a fork (`head_repository.full_name != github.repository`).
     - Checks out **only** the trusted `master` branch (`ref: master`) — **never** checks out or executes untrusted fork build scripts, Gradle plugins, npm scripts, Python scripts, or shell hooks in the privileged `workflow_run` context where `secrets.SONAR_TOKEN` is available.
     - Queries the GitHub REST API (`pulls/{number}`) to verify the PR is `open`, originates from a fork, and its `head.sha` matches `github.event.workflow_run.head_sha` (failing closed on closed PRs, non-fork PRs, or SHA mismatches).
     - Downloads the `sonar-fork-artifacts` archive from `github.event.workflow_run.id`, validates **every** archive entry in Python before extraction — rejecting any symlink, hardlink, special file (FIFO, char/block device, socket), absolute path, `..` path-traversal entry, or path outside the allowlisted prefixes (`services/`, `libs/`, `infra/migration-runner/`, and PR metadata JSON) — verifies the staged PR metadata (`pr_number`, `head_sha`, `head_ref`, `base_ref`) matches the API-verified PR, and overlays only validated regular files cleanly onto the trusted `master` checkout's workspace (`services/`, `libs/`, `infra/migration-runner/`, refreshing those directories cleanly without touching root build scripts or executing Gradle, npm, or Python from the archive).
     - Dynamically resolves explicit comma-separated existing directories and report files in the overlaid `master` workspace (rather than passing unexpanded `*` globs, which `sonar-scanner` does not expand for directory properties) and executes the standalone `sonar-scanner` CLI (never `./gradlew`) with:
       - `-Dsonar.projectBaseDir=.` (the trusted `master` checkout workspace root)
       - `-Dsonar.projectKey=ohbus_placement-portal-backend`
       - `-Dsonar.organization=ohbus`
       - `-Dsonar.host.url=https://sonarcloud.io`
       - `-Dsonar.sources` (dynamically resolved comma-separated existing `services/*/src/main`, `libs/*/src/main`, `infra/migration-runner/src/main` directories)
       - `-Dsonar.tests` (dynamically resolved comma-separated existing `services/*/src/test`, `libs/*/src/test`, `infra/migration-runner/src/test` directories)
       - `-Dsonar.java.binaries` (dynamically resolved comma-separated existing compiled `.class` directories under `services/*/build/classes/{java,kotlin}/main`, `libs/*/build/classes/{java,kotlin}/main`, `infra/migration-runner/build/classes/{java,kotlin}/main`)
       - `-Dsonar.coverage.jacoco.xmlReportPaths` (dynamically resolved comma-separated existing `services/*/build/reports/jacoco/test/jacocoTestReport.xml`, `libs/*/build/reports/jacoco/test/jacocoTestReport.xml`, `infra/migration-runner/build/reports/jacoco/test/jacocoTestReport.xml` files)
       - `-Dsonar.exclusions` and `-Dsonar.coverage.exclusions` (matching Decision 6)
       - `-Dsonar.pullrequest.key`, `-Dsonar.pullrequest.branch`, `-Dsonar.pullrequest.base`
     - Fails closed if `SONAR_TOKEN` is absent or empty, if resolved source or binary directory lists are empty, or if any archive validation, PR API verification, or `sonar-scanner` check fails.
8. **`.github/dependabot.yml`**:
   - Weekly update schedules across all 5 ecosystems:
     1. `package-ecosystem: "gradle"` (`directory: "/"`, plus `"/build-logic"` if separate)
     2. `package-ecosystem: "github-actions"` (`directory: "/"`)
     3. `package-ecosystem: "uv"` (`directory: "/tools"`)
     4. `package-ecosystem: "npm"` (`directory: "/services/admin-service/frontend"`)
     5. `package-ecosystem: "docker"` (`directory: "/infra/docker"` and `"/infra/compose"`)

#### Alternatives Considered & Rationale

- **Alternative A: Using `pull_request_target` for SonarCloud on fork PRs**: Rejected because `pull_request_target` checking out PR code and running `./gradlew sonar` grants untrusted fork build scripts (`build.gradle.kts`, KSP/annotation processors, Gradle init scripts) direct access to `SONAR_TOKEN` and repository write tokens. The `workflow_run` staging pattern with symlink rejection and `sonar-scanner` CLI keeps `SONAR_TOKEN` strictly isolated from untrusted code execution.

---

### Decision 8: Retention of Pinned Init Containers (`kafka-init`, `minio-init`, `postgres-init`)

#### Technical Specification

`infra/docker/kafka-init.Dockerfile` (`apache/kafka:4.4.0`), `infra/docker/minio-init.Dockerfile` (`bitnamilegacy/minio-client:2025.7.21-debian-12-r3`), and `infra/docker/postgres-init.Dockerfile` (`postgres:18.1`) remain pinned upstream infrastructure/init images running Python 3 scripts (`/opt/portal-infra/kafka_init.py`, `/opt/portal-infra/minio_init.py`, `/opt/portal-infra/postgres_init.py`) and are **excluded** from both the Distroless migration and GHCR publication.

#### Rationale

- `postgres-init.Dockerfile` is also the `postgres` database server image itself (`infra/compose/docker-compose.yml:562`), which requires PostgreSQL server binaries, `pg_isready`, `psql`, and `/docker-entrypoint-initdb.d` shell initialization hooks.
- `kafka-init.Dockerfile` and `minio-init.Dockerfile` invoke upstream `kafka-topics.sh` (requiring `apache/kafka` shell + JVM tooling) and `mc` (`minio-client`), respectively, inside local/CI Docker Compose stacks only.
- Rebuilding PostgreSQL, Kafka CLI, and `mc` onto Distroless would create high maintenance churn with zero production-image surface reduction because these containers are never published to `ghcr.io` or deployed to QA/production clusters.

---

## Risks / Trade-offs

- **GraalVM Native `--healthcheck` HTTP Client Reachability**: If `java.net.http.HttpClient` requires extra GraalVM reachability metadata when compiled natively across all 11 services, `native-evidence` could fail under `--network none`. **Mitigation**: Use `java.net.HttpURLConnection` (or raw `java.net.Socket` HTTP/1.1 `GET /api/v1/health` over `127.0.0.1`) inside `:libs:healthcheck` (`Healthcheck.kt`) with 3-second connect/read timeouts, and verify all 11 services in the `native-distroless-oci` matrix under `--network none`.
- **Custom `jlink` Module Closure Completeness**: Missing an indirect JDK service-provider module (e.g., `jdk.crypto.ec` for TLS/JWKS, `java.sql` / `java.naming` for Hikari/PostgreSQL, `jdk.unsupported` for Netty) causes `NoClassDefFoundError` or TLS handshake failures only at runtime. **Mitigation**: Union `jdeps` output with an explicit tested baseline module set and prove runtime startup + full `make full-verification` + `make stack-e2e` across all 11 services and 10 migrations in CI.
- **GitHub Runner Storage & Time Bounds (`nativeCompile` x 11 services x 2 arches)**: Building 22 native binaries sequentially (`max-parallel: 1`) plus `jvm-distroless-oci` consumes significant runner minutes and artifact storage. **Mitigation**: Retain `max-parallel: 1` and `timeout-minutes: 45` per native job, enable `gradle/actions/setup-gradle` + BuildKit `type=gha,mode=max` caching, and compress exported OCI archives with `zstd`.
- **Docker `export` Verification Timing**: `docker create` + `docker export` streams the rootfs tar for each service image in `docker_package.py` and `oci_artifact.py`. **Mitigation**: Stream tar reading sequentially (`mode="r|"`) in Python without extracting to disk, checking only required prefixes (`opt/java/`, `app/`), keeping verification sub-second per image and avoiding temp disk bloat.
- **Branch vs. Fork PR Permissions**: GitHub downgrades fork PR tokens, denying `security-events: write`, `id-token: write`, `attestations: write`, and `SONAR_TOKEN`. **Mitigation**: Conditionalize `upload-sarif` and `actions/attest-build-provenance@v4` (`inputs.enable_attestations`) on same-repo PRs (`github.event.pull_request.head.repo.fork == false`) while always uploading SARIF and build outputs as workflow run artifacts, and route fork SonarCloud analysis strictly through `sonar-fork.yml` `workflow_run` isolation.

---

## Migration Plan

1. **Unified `:libs:healthcheck` Foundation**:
   - Create `:libs:healthcheck` (`libs/healthcheck/build.gradle.kts` matching `libs/errors/build.gradle.kts` with `testImplementation(platform(libs.micronaut.bom))`, single `Healthcheck.kt` in `com.subhrodip.placementportal.health` using `java.net.HttpURLConnection`/`Socket` with 3s connect/read timeouts covered by minimal `java.base`, and single shared `HealthcheckTest.kt`), register it in `settings.gradle.kts`, wire `implementation(project(":libs:healthcheck"))` in `erp.service-conventions.gradle.kts` only when `plugins.hasPlugin("application") && project.path.startsWith(":services:")` (so `:infra:migration-runner` does not receive `healthcheck-*.jar`), do **not** add `services/platform-runtime/.../Healthcheck.kt`, and update the 11 `Application.kt` entrypoints to invoke `Healthcheck.probe(defaultPort = <PORT>)` on `--healthcheck` before `Micronaut.run`.
2. **Distroless Dockerfiles & Compose Alignment**:
   - Resolve and pin the multi-arch SHA-256 digests for `gcr.io/distroless/java-base-debian12:nonroot` and `gcr.io/distroless/cc-debian12:nonroot`.
   - Migrate `service.Dockerfile`, `gateway.Dockerfile` (`ENV SERVICE=gateway-service PORT=8080 JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp`), `platform-access.Dockerfile` (`ENV SERVICE=platform-access-service PORT=8081 JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp`), `migration.Dockerfile`, and `native-service.Dockerfile` to Distroless `nonroot` (`65532:65532`) with exec-form entrypoints and healthchecks (`/app/lib/*` + `com.subhrodip.placementportal.health.Healthcheck`, zero `/app/healthcheck/platform-runtime.jar`).
   - Update all 11 app service `healthcheck.test` blocks in `infra/compose/docker-compose.yml` to exec-form `CMD` invoking `/opt/java/bin/java -cp /app/lib/* com.subhrodip.placementportal.health.Healthcheck <PORT>`.
3. **Python Delivery Tooling & Tests**:
   - Update `oci_artifact.py`, `docker_package.py`, `docker_runtime.py`, `native_container.py`, `ci_delivery_matrix.py`, and `tools/tests/`. Run `uv run --project tools --locked pytest tools/tests/` and `make full-verification`.
4. **Gradle CycloneDX & SonarCloud**:
   - Add `org.cyclonedx.bom` and `org.sonarqube` to `gradle/libs.versions.toml` and configure root `build.gradle.kts`. Verify `./gradlew check cyclonedxBom --no-daemon` and `make ci`.
5. **Modular Workflows, Dependabot & Docs**:
   - Author `_reusable-ci.yml`, `ci-pr.yml`, `ci-branch.yml`, `ci.yml`, `release-promote.yml`, `codeql.yml`, `sonar-fork.yml`, and `.github/dependabot.yml`.
   - Validate all workflows with `actionlint`, `ci_delivery_matrix`, and `openspec validate --all --strict --no-interactive`.
   - Update `docs/operations.md` to match the final Distroless, GHCR, promotion, security, and fail-closed environment contracts.
   - Configure GitHub repository settings (`SONAR_TOKEN`, `qa` and `production` environments with manual approval on `production`, optional `QA_DEPLOY_ENABLED`/`PROD_DEPLOY_ENABLED` variables).

---

## Open Questions

None remain. All service names, ports, main classes, Distroless base contracts, GHCR vs. run-artifact boundaries, Gradle SonarCloud/CycloneDX properties, modular workflow triggers, fork-safe SonarCloud isolation, and fail-closed deployment environment gates are fully specified.
