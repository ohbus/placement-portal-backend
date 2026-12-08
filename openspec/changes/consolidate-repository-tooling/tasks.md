# Tasks

## 1. Baseline and tooling

- [x] 1.1 Inventory tracked executables and inline CLI bodies across Make, hooks, CI, Gradle, npm, Compose, images, contracts and docs. Record callers, supported inputs, evidence and intentional native launchers. Reconcile this inventory against the Kotlin migration and capture current gate results and representative failure outputs. Evidence: reconciled inventory covers all `100755` executables, Ruby/Node/Python/Shell helpers, inline CLI bodies, and intentional native launchers (`gradlew`, `openspec`, `ng`, `001-extensions.sql`, healthchecks); `make doctor`, `make check`, `make compose-config`, `scripts/check-ci-delivery-matrix.sh`, and `check-kotlin-runtime-contracts.py` passed while representative negative fixtures (`--mode baseline`, bad runtime contract, nonexistent Compose project) failed closed.
- [x] 1.2 Add the locked uv project and Ruff under `tools/`. Document the pinned toolchain and verify clean macOS and Linux setups, a stale-lock failure, and no new root environment or cache paths. Evidence: `tools/` (`pyproject.toml`, `uv.lock`, `.python-version`, `.gitignore`, `portal_tools/`, `tests/test_smoke.py`), `Makefile` `doctor`, `.gitignore`, `.dockerignore`, and `docs/development.md` updated; `uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, `uv run --project tools --locked pytest tools/tests/` (3 passed), and temp stale-lock rejection passed with zero root caches/venvs.
- [x] 1.3 Provision pinned uv in each consuming CI job before its first migrated caller lands. Verify the contract, delivery, native, recovery and full-verification jobs have uv before direct or Make-driven invocation. Evidence: `.github/workflows/ci.yml` pins `astral-sh/setup-uv@v5` (`0.12.17`, `tools/uv.lock` cache) in all 5 jobs plus `uv lock --check`, `ruff`, and `pytest` in `contract-and-structure`; `actionlint` and `scripts/check-ci-delivery-matrix.sh` passed.

## 2. Host-side gates and frontend tooling

- [x] 2.1 Port the Ruby and shell validators and move existing Python checks by caller group. Update Make, hooks where needed, fixture references and docs. Verify `make imports` and affected Make targets, including invalid YAML, missing evidence, and rejected security configuration. Evidence: ported 4 Ruby, 7 Shell, and 8 Python validators into `tools/src/portal_tools/checks/`; `make imports`, `make check`, `make kotlin-migration-strict`, `ruff check .`, and `53` pytest tests (including negative YAML alias/duplicate-key, missing evidence, and security config cases) passed.
- [x] 2.2 Switch existing CI calls in the same commit as each migrated command and retire repository Ruby setup when its last caller is gone. Verify the delivery matrix check, lock validation and each affected CI entry point. Evidence: `Makefile` and `.github/workflows/ci.yml` switched to `uv run --project tools --locked python -m portal_tools.checks.*`, `ruby/setup-ruby` and `ruby` in `make doctor` retired, 19 superseded `scripts/*.{rb,sh,py}` deleted; `actionlint`, `uv lock --check`, and `ci_delivery_matrix` passed.
- [x] 2.3 Port admin generators and checks behind the existing npm names. Verify generated TypeScript parity after the provenance path update, the three npm commands and the production frontend build. Evidence: ported `generate-admin-client.mjs`, `check-admin-material.mjs`, `check-admin-runtime.mjs` to `tools/src/portal_tools/frontend/` and deleted `.mjs` files; `npm run generate:client`, `npm run check:material`, `npm run check:runtime`, `npm run build`, and `test_frontend_tooling.py` passed.

## 3. Delivery flows

- [ ] 3.1 Port packaging and JVM, OCI and native verification. Update the CI matrix validator atomically with the native workflow commands and verify it rejects missing native verification steps. Verify `make compose-config`, package and runtime smoke commands, fixture artifact metadata, checksums and BOMs, and failure on missing or invalid artifacts.
- [ ] 3.2 Port telemetry, full verification, and the synthetic stack journey in executable slices. Update live fixture evidence paths and symbol anchors with their callers. Verify core and full profiles, runtime evidence content, bounded retries, and project-scoped teardown on success, failure and interruption. Verify a pre-existing same-name sentinel project and volume survive, a concurrent same-name invocation is rejected, and a fresh explicit project name still works.

## 4. Container initialization

- [ ] 4.1 Migrate Postgres, Kafka and MinIO init paths and their Compose wiring. Verify fresh initialization, reuse of existing volumes, idempotent reruns where supported, dependency failure, and unchanged database privileges, topics, bucket policies and readiness.

## 5. Integration and cleanup

- [ ] 5.1 Audit remaining old interpreter calls and paths against the inventory, remove superseded scripts and setup, and verify developer instructions from a clean checkout.
- [ ] 5.2 Verify `make openspec`, `make imports`, `make check`, `make ci`, packaging and native/OCI jobs, and `make full-verification`. Record evidence and close Ponytail review before completing the change.
