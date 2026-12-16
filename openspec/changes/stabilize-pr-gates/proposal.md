# Proposal

## Why

Open dependency-update pull requests are blocked by a CycloneDX 3.x API change,
CodeQL's Kotlin compiler support boundary, and a transient dependency download
failure. Shared CI also has packaging and teardown paths that can hide failures.

## What Changes

- Make the CycloneDX configuration compatible with the supported plugin API.
- Keep CodeQL fail-closed for Kotlin versions it cannot analyze; do not merge
  dependency updates that would silently remove compiled-language analysis.
- Correct shared service image packaging and delivery teardown verification.
- Version the local PostgreSQL data volume by major version so an image upgrade
  cannot reuse an incompatible data directory; document explicit data migration
  steps without deleting the previous volume.

- Require exactly one active implementation dependency on the pinned native plugin.
- Record verification evidence and the disposition of each open PR.

## Impact

Build logic, CI workflows, delivery tooling, and OpenSpec verification records.
