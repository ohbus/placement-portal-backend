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
