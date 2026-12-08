# Development Guide

## Canonical workflow

Use the root Makefile. It keeps Gradle, OpenSpec, and helper scripts behind
stable named targets:

```bash
make help
make doctor
make projects
make build
make check
make ci
make self-checks
make integration-test # requires Docker
make core-up
make core-verification # isolated core-mode rebuild, migrations, health, and E2E
make full-verification # rebuilds, exercises, and tears down an isolated stack
make package-smoke
```

The `test`, `integration-test`, `build`, `clean`, and `self-checks` targets
serialize access to this checkout's shared Gradle build and test-report output
with a repository-local lock. This prevents concurrent Gradle writers from
corrupting report files. Contract, OpenSpec, documentation, and infrastructure
checks do not take that lock, so they may still run in parallel. If a process is
hard-killed, remove the ignored `.gradle-output.lock/` directory only after
confirming no Gradle target is still running.

`make check` is the Docker-free local repository gate. The serialized
`make integration-test` target is the PostgreSQL/Kafka Testcontainers
reliability proof and is included by the authoritative `make ci` gate. The
integration target and `make ci` require Docker. `make core-verification` is
the isolated core Compose gate: it rebuilds application images without
telemetry, applies and verifies one-shot migrations, waits for every
application health gate, runs authenticated E2E, and removes only its project
and volumes. `make full-verification` performs the same flow with telemetry
enabled and a live telemetry assertion. It also checks every built application
and migration image contains its packaged runtime entrypoint inside Docker;
`make package-smoke` remains a separate host-built checksum/SBOM artifact gate.

All Kotlin code must use the `com.subhrodip.placementportal.<service>` package
and the Gradle group `com.subhrodip`; this applies to service code, tests, and
generated application entry points. The Kotlin/Micronaut migration is complete:
all in-scope services, libraries, tests, and the migration runner are Kotlin
targeting JVM 25, with zero Java sources permitted in scope under
`make kotlin-migration-strict`.

Use imports for every referenced package or type. Fully qualified package names
are allowed only in `package` and `import` declarations; the `make imports`
check enforces this for Java and Kotlin source.

The configured Java toolchain is 25 and the Kotlin compiler targets JVM 25.
Install or configure a Java 25 toolchain before compiling service code; the
internal wrapper resolves Gradle 9.9.1.

Repository Python tooling lives in `tools/` (`portal-tools`) using Python 3.13
(pinned in `tools/.python-version`) and `uv` (`0.12.17`). All Python virtualenvs
and caches stay under `tools/` rather than the repository root. Verify and run
the locked tooling environment with:

```bash
uv lock --check --project tools
uv run --directory tools --locked ruff check .
uv run --project tools --locked pytest tools/tests/
```

`make check` remains Docker-free for ordinary local validation. `make ci` is
the complete CI-equivalent gate and includes the build, self-checks, and
Docker-backed integration proof.

Native-image delivery is capability-gated with `make native-image-capability`.
The shared service convention provides GraalVM native executable targets for
all 11 application services and includes each service's project-owned
`META-INF/native-image` metadata in the native build. The CI native matrix
builds and type-checks those executables. Gateway, audit-service, admissions,
finance, platform-access, communication-service, document-service, assessment,
academics, and admin-service native compilation and startup have been verified locally. Analytics
reaches `ServerStartupEvent` without reflection failure under the dependency-free
probe. CI serializes matching amd64 and arm64 native runners and builds
architecture-tagged native OCI images with bounded health verification and
cleanup. `actionlint .github/workflows/ci.yml` passes for the serialized
amd64/arm64 matrix, while Task 10.5 remains open until hosted matrix execution
and every native artifact also has packaged OCI and startup/readiness evidence.

## Contracts and requirements

Change public behavior in this order: capability spec, machine-readable contract, implementation, tests, documentation, and task verification. Run:

```bash
make openspec
```

Keep detailed execution state in the OpenSpec task tracker; do not create a second progress ledger.

## Source layout

- `services/` — service implementation.
- `contracts/` — shared contracts only.
- `build-logic/` — Gradle conventions.
- `infra/` — local and delivery support.
- `tools/` — locked Python 3.13 repository tooling (`portal-tools`).
- `docs/` — detailed documentation and orchestration.
