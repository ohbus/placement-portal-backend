# Tasks

## Native GHCR promotion (#29)

- [ ] Verify exact tag and push identity, plain and tag-prefixed summaries, failed pushes, and missing, duplicate, malformed or mixed digest lines with synthetic workflow tests.
- [ ] Verify 22 matching payloads produce 11 indexes from immutable sources and missing or mismatched payloads block all assembly.
- [ ] Verify both attestations use the saved same-run digest and matching service SBOM. Test tag movement, incomplete manifests and missing, invalid or ambiguous SBOMs.
- [ ] Record workflow lint, delivery contract tests, repository checks and master-run evidence for all 11 published indexes and both GHCR attestations per index.

## Gradle dependency mirror fallback

- [x] Keep the HTTPS mirror fallback deliberate and verify all resolved plugin/dependency metadata and artifacts with checked-in SHA-256 metadata; verify with focused repository-contract tests and strict Gradle resolution. Evidence: `./gradlew --write-verification-metadata sha256 test --refresh-dependencies --no-daemon` generated the refreshed 1,191-artifact baseline after rebasing onto `ef980db`, `uv run --project tools --locked pytest tools/tests/test_gradle_repository_mirror.py` passed 2 tests, `./gradlew --dependency-verification=strict help --refresh-dependencies --no-daemon` passed, and `make check` passed.

## Earlier PR gate work

- [x] Record baseline PR, review-thread, and check inventory. Evidence: 21 open Dependabot PRs (#8-#28), zero unresolved review threads, and failures in #8, #22, #23, #25, #26, and #27.
- [x] Adapt CycloneDX configuration and verify the build-logic path. Evidence: `./gradlew :build-logic:compileKotlin --no-daemon --rerun-tasks` and `./gradlew :build-logic:test --no-daemon` passed in commit `e334792`.
- [x] Fix shared image packaging and delivery teardown verification. Evidence: scoped Docker/CI checks passed; lifecycle tests passed (29 tests), including network collision and teardown failure cases. Native GraalVM binaries now use `--static-nolibc` to avoid a `libz.so.1` dependency in the pinned Distroless runtime; the pushed CI matrix is the required amd64/arm64 startup evidence.
- [x] Prepare clean-checkout full verification artifacts. Evidence: the reusable CI full-verification job runs `./gradlew installDist --no-daemon` before `make full-verification`, and the CI delivery matrix contract rejects a missing or misordered preparation step.
- [x] Re-run repository checks and Ponytail review; record evidence. Evidence: `make check`, `make imports`, `git diff --check`, workflow lint, Compose config, strict OpenSpec validation, and 26 focused CI contract tests passed; the CI delivery matrix now requires the PR reusable-workflow job to grant `packages: write` while preserving `publish_ghcr: false` and fork-gated attestations; native capability exact-version and fail-closed regression tests passed; Ponytail review reported no valid findings.
- [x] Update PR dispositions without merging code. Evidence: PRs #22, #23, #26, #27, and #28 remain closed as unsupported/incomplete Kotlin 2.5.0 updates; #25 became empty and closed after the CycloneDX fix landed on `master`; #8 requires a check rerun for Maven Central HTTP 429.
- [x] Version the local PostgreSQL volume for the 19.0 image and document the explicit migration path. Evidence: `postgres-data-v19` Compose mapping and `test_postgres_major_upgrade_uses_a_versioned_persistent_volume` passed; `make check`, `make imports`, `make compose-config`, `actionlint .github/workflows/*.yml`, `uv lock --check --project tools`, locked Ruff, strict OpenSpec validation, `git diff --check`, and the focused delivery tests (5 passed) passed; Ponytail review found no valid Must/Should findings.

- [x] Verify active native plugin declarations, comments and conflicts with 63 focused delivery tests, Ruff, `make imports`, `make check`, strict OpenSpec validation, and Ponytail review; nested comments and strings are ignored and invalid, duplicate, or conflicting declarations fail closed.
