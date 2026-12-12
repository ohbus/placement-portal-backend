# Tasks

- [x] Record baseline PR, review-thread, and check inventory. Evidence: 21 open Dependabot PRs (#8-#28), zero unresolved review threads, and failures in #8, #22, #23, #25, #26, and #27.
- [x] Adapt CycloneDX configuration and verify the build-logic path. Evidence: `./gradlew :build-logic:compileKotlin --no-daemon --rerun-tasks` and `./gradlew :build-logic:test --no-daemon` passed in commit `e334792`.
- [x] Fix shared image packaging and delivery teardown verification. Evidence: scoped Docker/CI checks passed; lifecycle tests passed (28 tests), including network collision and teardown failure cases.
- [x] Re-run repository checks and Ponytail review; record evidence. Evidence: `make check`, `make imports`, `git diff --check`, workflow lint, Compose config, and strict OpenSpec validation passed; Ponytail review reported no valid findings.
- [x] Update PR dispositions without merging code. Evidence: PRs #22, #23, #26, #27, and #28 are blocked/incomplete for Kotlin 2.5.0 CodeQL coverage and must remain closed; #8 requires a check rerun for Maven Central HTTP 429; #25 requires the CycloneDX compatibility commit before rerun.

