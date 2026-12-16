# Design

Read the affected Gradle convention plugin, reusable workflows, Docker build
inputs, and delivery lifecycle tests before editing. Prefer existing task APIs
and verification helpers. Dependency updates requiring unsupported CodeQL
compiler versions remain blocked rather than weakening analysis.

Native GraalVM application binaries use `--static-nolibc` so zlib and other
non-libc runtime libraries are self-contained while glibc remains compatible
with the pinned Debian Distroless image. The native OCI matrix must start both
amd64 and arm64 images successfully.

The full-verification job builds JVM `installDist` outputs immediately before
running the Compose verification so its Dockerfiles have the required local
artifacts after a clean checkout.

The pull-request caller grants the reusable workflow's native OCI job
`packages: write` at the invocation-job scope, while keeping
`publish_ghcr: false` and disabling attestations for fork heads. This supplies
the permission ceiling required for workflow initialization without granting
package write access to the dependency-review job.

Local PostgreSQL data volumes are named by server major version
(`postgres-data-v19`). `make infra-down` preserves these volumes, and changing
the image pin creates a fresh volume instead of attaching an older data
directory. The previous volume remains available for an operator-led,
backup-backed `pg_dump`/`pg_restore` or `pg_upgrade` migration; no command
silently deletes or upgrades it.

The native capability verifier accepts only the pinned
`native-gradle-plugin:1.1.20` version and fails closed for other versions.

The native capability verifier requires exactly one active
`implementation("org.graalvm.buildtools:native-gradle-plugin:1.1.20")` declaration.
Ignore line and block comments. Missing, unsupported, duplicate or conflicting
declarations must exit with code 2.
