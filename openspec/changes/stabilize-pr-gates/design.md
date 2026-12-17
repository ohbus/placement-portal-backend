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

## Native GHCR promotion (#29)

Tag the tested image with the exact push reference. Preserve push failures and
reject duplicate or malformed digest lines even alongside a valid summary.
Upload the registry digest with its service and architecture in the named
JSON payload. Validate the entire 11 × 2 matrix before passing immutable
repository digest references to Buildx.

Resolve each commit tag once after assembly and upload the service map as
`ghcr-native-digests`. Attestation jobs download that map and the current
run's `gradle-build-artifacts`. Using the saved digest for both subjects
prevents tag movement between jobs from redirecting either attestation.
Require all 11 jobs to succeed before QA deployment.

## CI dependency mirror tradeoff

Gradle keeps the HTTPS Google-hosted Maven Central mirror ahead of Maven
Central so a transient endpoint failure, including a `429`, can fall through
to the other repository. `allowInsecureContinueWhenDisabled.set(true)` is a
deliberate availability setting: it permits repository fallback after
communication errors, but it is not an integrity control. The checked-in
`gradle/verification-metadata.xml` verifies repository metadata and every
resolved plugin/dependency artifact with SHA-256 in Gradle's default strict
mode. `gradle.properties` also sets
`org.gradle.dependency.verification=strict` so CI keeps that mode explicit
even if Gradle's default changes. A mirror and Maven Central therefore cannot
silently provide different content.
Both endpoints remain HTTPS; signatures are not enabled, so this protects
artifact integrity rather than proving publisher identity.
