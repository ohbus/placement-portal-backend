# Proposal

## Why

Repository checks and delivery scripts use Ruby, Bash, Node, and unmanaged Python. A single locked Python project would make the tooling easier to run and maintain across local development and CI.

## What Changes

- Move first-party validation, code generation, verification orchestration, and infrastructure initialization logic to Python in stages.
- Consolidate Python source, configuration, lockfile, tests, and local caches under `tools/`.
- Keep Make targets, Git hooks, CI workflows, Gradle/npm entry points, and Compose service names as the supported interfaces.
- Retain the JVM and frontend application toolchains, declarative configuration, SQL migrations, and platform-required launchers.

## Capabilities

### Modified Capabilities

- `platform/local-development-and-delivery` gains requirements for locked tooling and verification parity. The capability is currently defined by the pending bootstrap change. Establish its main spec before archiving this change.

## Impact

Make, CI, hooks, scripts, Compose initialization, frontend tooling, docs, and live evidence references. Local contributors and CI jobs running repository checks will need uv. Retiring direct `scripts/` paths requires updating their callers and documentation in the same migration batch.
