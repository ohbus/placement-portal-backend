# Tasks

All tasks below follow the mandatory **Three-Phase Task Execution Protocol** defined in [`specs/platform/foss-governance-and-documentation/spec.md`](specs/platform/foss-governance-and-documentation/spec.md) and [`design.md`](design.md). No task may begin implementation until its **Pre-Implementation Evidence & Verification** checks pass and baseline output is recorded, and no task checkbox may be marked `[x]` until its **Post-Implementation Verification & Evidence** checks pass after the final edit for that task.

## 1. Baseline Inventory, FOSS Licensing, and Package Manifest Alignment

- [ ] 1.1 Capture full repository baseline inventory, verify parallel change isolation, and establish baseline check gates before any edits
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Run `git status --short` and `git ls-files` (counting root entries and checking `.serena/`, `.agents/skills/`, `.githooks/`, `.github/`, and `docs/`) to record the exact clean/untracked workspace baseline.
    - Confirm `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` status (`git status --short openspec/changes/ci-cd-ghcr-distroless-security-sonar/`) and verify zero file overlap with `openspec/changes/prepare-foss-repository/`.
    - Confirm zero pre-existing tracked references to `AGENTS.md` or `.serena` outside `.serena/` and `openspec/changes/prepare-foss-repository/` via `git grep -nE 'AGENTS\.md|\.serena' -- ':!openspec/changes/prepare-foss-repository/'` (expect only `.serena/` self-references or empty external matches).
    - Verify `tools/src/portal_tools/checks/security_config.py` and `tools/src/portal_tools/checks/domain_docs.py` target files (`docs/operations.md`, `services/gateway-service/README.md`, `services/platform-access-service/README.md`, `services/communication-service/README.md`, `services/audit-service/README.md`, `services/analytics-service/README.md`) are present and unmodified.
    - Halt and resolve if any baseline precondition fails or if unexpected modifications exist in unrelated files; keep `[ ]` unchecked until resolved.
  - **Implementation Scope**:
    - Read-only baseline capture and verification only; do not modify repository source, docs, manifests, `.agents/skills/`, `.githooks/`, or `openspec/changes/ci-cd-ghcr-distroless-security-sonar/`.
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Run `make format`, `make security-config`, `uv lock --check --project tools`, `uv run --project tools --locked python -m portal_tools.checks.domain_docs`, `make openspec`, and `make check`.
    - Record the exact exit status, test count (`pytest` / Gradle test summary if executed in `make check`), and git baseline inventory (`build-logic/bin/` untracked, `ci-cd-ghcr-distroless-security-sonar/` untouched, `.agents/skills/` and `.githooks/` intact) before marking `[x]`.

- [ ] 1.2 Add root `LICENSE` (`AGPL-3.0-only`) and align license metadata in `services/admin-service/frontend/package.json` and `tools/pyproject.toml`
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Confirm root `LICENSE` does not exist (`test ! -e LICENSE`), and read `services/admin-service/frontend/package.json` and `tools/pyproject.toml` to verify current metadata (`"private": true` on `placement-portal-admin`, `classifiers = ["Private :: Do Not Upload"]` on `portal-tools`, and absence of any conflicting license field).
    - Run `uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, and `uv run --project tools --locked pytest tools/tests/` to establish a clean pre-edit baseline for Python tooling and lockfile integrity.
    - Verify `services/admin-service/frontend/package.json` parses cleanly via `python3 -c 'import json; json.load(open("services/admin-service/frontend/package.json", encoding="utf-8"))'`.
    - Halt and resolve if `tools/uv.lock` drifts or baseline `ruff`/`pytest` fails; do not edit manifests until green.
  - **Implementation Scope**:
    - Create root `LICENSE` containing the complete, verbatim official text of the **GNU Affero General Public License, Version 3** (`AGPL-3.0-only`, dated 19 November 2007), with zero trailing whitespace.
    - Edit `services/admin-service/frontend/package.json` to add `"license": "AGPL-3.0-only"` immediately after `"private": true`, preserving `"private": true`, scripts, and all dependencies verbatim.
    - Edit `tools/pyproject.toml` to add `license = "AGPL-3.0-only"` (PEP 639 SPDX identifier), preserving `classifiers = ["Private :: Do Not Upload"]` and all dependencies/tool config; do NOT publish or remove private markers and do NOT modify `tools/uv.lock` unless `uv` strictly requires it (expected: no lockfile mutation).
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Verify root `LICENSE` header/version ("GNU AFFERO GENERAL PUBLIC LICENSE", "Version 3, 19 November 2007") and check zero trailing whitespace via `make format`.
    - Validate `services/admin-service/frontend/package.json` with `python3 -c 'import json; d = json.load(open("services/admin-service/frontend/package.json", encoding="utf-8")); assert d["private"] is True and d["license"] == "AGPL-3.0-only"'`.
    - Validate `tools/pyproject.toml` with `python3 -c 'import tomllib; d = tomllib.load(open("tools/pyproject.toml", "rb")); assert d["project"]["license"] == "AGPL-3.0-only" and "Private :: Do Not Upload" in d["project"]["classifiers"]'`.
    - Run `uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, `uv run --project tools --locked pytest tools/tests/`, and `make format`; confirm `git diff tools/uv.lock` is empty and record exact outputs before marking `[x]`.

## 2. Root Minimalism and Agent/IDE Artifact Hygiene

- [ ] 2.1 Update `.gitignore` to suppress nested `bin/` outputs and local agent/IDE state while preserving existing ignore rules
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Read `.gitignore` in full to confirm exact existing rules (`services/*/bin/`, Gradle, `.env`, `infra/**/data/`, `infra/**/secrets/`, `tools/.venv/`, Angular cache, etc.).
    - Run `git status --short` and `git check-ignore -v build-logic/bin/ .serena/ AGENTS.local.md GEMINI.md CLAUDE.md` to confirm `build-logic/bin/` currently shows as untracked/unignored and that the listed agent paths are not yet ignored.
    - Halt and resolve if `.gitignore` is missing expected secret/build ignores; keep `[ ]` unchecked until confirmed.
  - **Implementation Scope**:
    - Edit `.gitignore` to replace `services/*/bin/` with `**/bin/` so `build-logic/bin/`, `services/*/bin/`, and any nested module IDE `bin/` outputs are ignored uniformly.
    - Append an agent/IDE scratch ignore block to `.gitignore` covering `.serena/`, `AGENTS.local.md`, `GEMINI.md`, and `CLAUDE.md` while keeping `.agents/skills/` and `.githooks/` tracked.
    - Preserve all existing ignore entries (`**/build/`, `.env`, `.env.*`, `!.env.example`, `infra/**/data/`, `infra/**/secrets/`, `*.p12`, `*.jks`, `tools/.venv/`, etc.) and ensure zero trailing whitespace.
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Run `git check-ignore -v build-logic/bin/ services/gateway-service/bin/ .serena/ AGENTS.local.md GEMINI.md CLAUDE.md` and confirm every path matches `.gitignore`.
    - Run `git status --short` and verify `build-logic/bin/` no longer appears as untracked.
    - Run an explicit dotfile trailing-whitespace check on `.gitignore` (`python3 -c 'from pathlib import Path; lines=Path(".gitignore").read_text("utf-8").splitlines(); bad=[i+1 for i,l in enumerate(lines) if l.rstrip(" \t")!=l]; assert not bad, bad; print("gitignore trailing-ws clean")'`) and run `make format`.
    - Record command outputs before marking `[x]`.

- [ ] 2.2 Audit `AGENTS.md` and `.serena/` against `design.md` rule mapping, remove them cleanly, and preserve `.agents/skills/` and `.githooks/`
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Read `AGENTS.md` and `.serena/` files (`.serena/.gitignore`, `.serena/project.yml`, `.serena/memories/memory_maintenance.md`, and note untracked `.serena/project.local.yml`) in full and verify line-by-line against the Rule Migration Mapping table in `openspec/changes/prepare-foss-repository/design.md` so zero durable engineering or documentation invariants are omitted from the migration targets (`CONTRIBUTING.md`, `docs/governance.md`, `docs/decisions/`, `.github/`).
    - Verify `.agents/skills/` (`ls -la .agents/skills`) contains `.openspec-target` and all six `openspec-*` skill directories, and verify `.githooks/` (`ls -la .githooks`) contains `README.md`, `pre-commit`, and `pre-push`.
    - Confirm `GEMINI.md` and `CLAUDE.md` are absent (`test ! -e GEMINI.md && test ! -e CLAUDE.md`).
    - Halt and resolve if any rule in `AGENTS.md` or `.serena/memories/memory_maintenance.md` lacks a documented disposition in `design.md`; keep `[ ]` unchecked until resolved.
  - **Implementation Scope**:
    - Remove tracked `AGENTS.md` via `git rm AGENTS.md`.
    - Remove tracked `.serena/` files (`.serena/.gitignore`, `.serena/project.yml`, `.serena/memories/memory_maintenance.md`) via `git rm -r .serena` and delete untracked `.serena/project.local.yml` plus the empty `.serena/` directory from disk.
    - Do NOT modify or delete `.agents/skills/`, `.githooks/`, or `openspec/changes/ci-cd-ghcr-distroless-security-sonar/`.
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Confirm `test ! -e AGENTS.md && test ! -e .serena && test ! -e GEMINI.md && test ! -e CLAUDE.md`.
    - Confirm `.agents/skills/` and `.githooks/` remain intact and unmodified via `git status --short .agents .githooks` and `ls -la .agents/skills .githooks`.
    - Run `git grep -nE 'AGENTS\.md|\.serena' -- ':!openspec/changes/prepare-foss-repository/'` and verify zero tracked references remain outside the change folder.
    - Run `make format` and `make openspec`, and record all outputs before marking `[x]`.

## 3. Root `README.md` and Actionable `CONTRIBUTING.md`

- [ ] 3.1 Streamline root `README.md` into a concise OSS landing page
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Read existing root `README.md`, `Makefile` targets (`help`, `doctor`, `check`, `ci`, `core-up`, `core-verification`, `full-verification`), `gradle.properties`, `settings.gradle.kts`, and `docs/README.md` to verify exact pinned versions (Kotlin 2.4.21, Micronaut Platform 5.2.7, JVM 25, Gradle 9.9.1) and service/module names.
    - Confirm `LICENSE` exists at root (from Task 1.2) and `AGENTS.md` / `.serena/` are absent (from Task 2.2).
    - Check whether `security_config.py` or `domain_docs.py` asserts any anchors in root `README.md` (expected: none, verify via `git grep -n 'README.md' tools/src/`).
    - Halt and resolve if pinned versions or target names in `Makefile` / `gradle.properties` differ from `design.md` or `spec.md`; keep `[ ]` unchecked until resolved.
  - **Implementation Scope**:
    - Rewrite root `README.md` as a concise, high-signal OSS entry point for `ohbus/placement-portal-backend` containing:
      - Project purpose (multi-tenant higher-education placement portal backend) and pinned technology stack (Kotlin 2.4.21, Micronaut Platform 5.2.7, JVM 25, Gradle 9.9.1, Python 3.13 / `uv` tooling).
      - GNU Affero General Public License v3.0 (`AGPL-3.0-only`) summary and link to `LICENSE`.
      - Canonical quick-start workflow referencing `make help`, `make doctor`, `make check`, `make ci`, `make core-up`, `make core-verification`, and `make full-verification` (without duplicating deep Compose/operational playbooks or internal migration ledgers).
      - Concise repository directory map (`contracts/`, `services/`, `libs/`, `build-logic/`, `infra/`, `tools/`, `docs/`, `openspec/`, `.github/`).
      - Navigation links to `docs/README.md`, `CONTRIBUTING.md`, `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, and `.github/SUPPORT.md`.
    - Ensure zero trailing whitespace and zero references to `AGENTS.md` or `.serena/`.
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Verify `README.md` contains all required stack identifiers, `AGPL-3.0-only` link to `LICENSE`, canonical Make targets, directory map, and `.github/` + `docs/` links.
    - Verify existing relative links (`LICENSE`, `CONTRIBUTING.md`, `docs/README.md`, `Makefile`) resolve on disk, and record the three planned Group 5 `.github/` link targets (`.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, `.github/SUPPORT.md`) for full link resolution in Tasks 5.1 and 6.1.
    - Run `make format`, `make security-config`, and `uv run --project tools --locked python -m portal_tools.checks.domain_docs`, and record outputs before marking `[x]`.

- [ ] 3.2 Upgrade `CONTRIBUTING.md` into an actionable public contributor standard migrating all durable `AGENTS.md` engineering rules
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Read existing `CONTRIBUTING.md`, `openspec/changes/prepare-foss-repository/design.md` (Rule Migration Mapping table already verified in Task 2.2), and `git show "$(git log -n 1 --diff-filter=AMCR --format=%H -- AGENTS.md):AGENTS.md"` (if needed for exact wording verification of rules #1–#10).
    - Inspect `Makefile` targets (`format`, `imports`, `kotlin-migration-strict`, `architecture`, `security-config`, `security-matrix`, `privacy`, `contracts`, `errors`, `telemetry`, `kotlin-runtime-contracts`, `openspec`, `test`, `check`, `ci`) and `.githooks/` (`pre-commit`, `pre-push`) to ensure every referenced command matches actual repository targets.
    - Halt and resolve if any Makefile target or package/group convention in `build.gradle.kts` / `build-logic/` differs from `design.md`; keep `[ ]` unchecked until resolved.
  - **Implementation Scope**:
    - Rewrite `CONTRIBUTING.md` to codify every durable public engineering and contribution rule:
      - **GNU AGPL-3.0 Inbound Contributions & Licensing**: State that all contributions to `ohbus/placement-portal-backend` are licensed under `AGPL-3.0-only` (`LICENSE`), with no CLA/DCO bot required beyond AGPL-3.0 compliance.
      - **OpenSpec Source of Truth & Two-Stage Task Evidence Gate**: Update and validate relevant OpenSpec proposal/spec/design/tasks (`make openspec`) before changing behavior; gather and record **pre-task baseline evidence** before editing and **post-task verification evidence** before marking any task complete.
      - **Smallest Complete Change & Iterative Review Closure**: Read callers, specs, and affected artifacts first; make minimal, cohesive changes in small PRs; critically assess every Must/Should review finding, fix every valid finding, and iterate review + verification until ship-ready with zero waived valid findings.
      - **Fail-Closed Security Boundaries**: Never fall back to email identity, a default tenant, an unscoped principal, cached allow decisions, anonymous access, permissive configuration, or a successful prior authorization when identity, scope, MFA, reason, validation, audit, or a required dependency is missing, stale, invalid, ambiguous, or unavailable.
      - **Java/Kotlin Imports, Coordinates & Strict Kotlin Boundary**: Use explicit imports in Java and Kotlin (fully qualified names allowed only in `package` and `import` declarations, enforced by `make imports`), maintain strict Kotlin/JVM 25 compliance (`make kotlin-migration-strict`), keep all Gradle groups under `com.subhrodip`, and keep all implementation and test packages under `com.subhrodip.placementportal.<service>`.
      - **Service Ownership & Contracts-First Boundaries**: Keep persistence, repositories, Flyway migrations, and service authorization isolated inside the owning service under `services/`; place shared REST, Kafka, JSON Schema, error, authorization, KPI, and SLO contracts in `contracts/` first (`make architecture`, `make contracts`, `make errors`).
      - **Synthetic Data Only & Privacy Hygiene**: Never commit real institutional PII, student/employer records, credentials, or document bytes; use synthetic fixtures only.
      - **Conventional Commits & Required Verification Gates**: Use focused conventional commits (`feat:`, `fix:`, `docs:`, `chore:`, `build:`, `ci:`, `refactor:`, `test:`), run `make format`, `make imports`, `make openspec`, `make check`, `make ci`, and `tools/` `uv` checks (`uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, `uv run --project tools --locked pytest tools/tests/`), and document opt-in `.githooks/` (`git config core.hooksPath .githooks`).
    - Exclude internal agent-harness mechanics (`invoke_subagent`, parent/worker delegation, `Ponytail` skill invocation names) while preserving the full engineering substance.
    - Ensure zero trailing whitespace and valid relative links (`LICENSE`, `docs/README.md`, `openspec/`, etc.).
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Cross-check `CONTRIBUTING.md` line-by-line against `design.md` Rule Migration Mapping (#1, #2, #5, #6, #7, #8, #9, #10) and `spec.md` scenario requirements to confirm 100% coverage and zero internal harness leakage (`invoke_subagent`, `Ponytail`, `AGENTS.md`, `.serena`).
    - Verify relative links resolving to existing files (`LICENSE`, `docs/README.md`, `docs/development.md`, `docs/architecture.md`, `.githooks/README.md`) and record planned Group 4/5 links (`docs/governance.md`, `docs/decisions/README.md`, `.github/SECURITY.md`, `.github/PULL_REQUEST_TEMPLATE.md`) for verification in Tasks 4.2, 5.1, 5.2, and 6.1.
    - Run `make format`, `make security-config`, `uv run --project tools --locked python -m portal_tools.checks.domain_docs`, and `make openspec`, and record outputs before marking `[x]`.

## 4. Centralized `docs/` Architecture, Decisions (ADRs), Governance, and Changelog

- [ ] 4.1 Author `docs/decisions/README.md` and the five numbered ADRs (`0001`–`0005`) grounded strictly in verified repository state
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Read `docs/architecture.md`, `docs/development.md`, `docs/operations.md`, `docs/error-handling.md`, `docs/platform-access.md`, `docs/privacy-operations.md`, `build.gradle.kts`, `gradle.properties`, `settings.gradle.kts`, `tools/pyproject.toml`, and `compose.yaml` (or targeted sections) to verify every technical fact, version, module name, and check command cited in ADRs 0001–0005.
    - Confirm `docs/decisions/` does not yet exist (`test ! -e docs/decisions`).
    - Halt and resolve if any version, module list, or security/tooling invariant in repository files diverges from `design.md`; keep `[ ]` unchecked until reconciled.
  - **Implementation Scope**:
    - Create `docs/decisions/README.md` with an ADR index table (ID, Title, Status, Scope), brief ADR authoring policy (immutable numbered records under `docs/decisions/`), and link back to `../README.md`.
    - Create the five numbered ADRs using the uniform structure (`# ADR-NNNN: <Title>`, `Status: Accepted`, `Date`, `Scope`, `## Context`, `## Decision`, `## Consequences`, `## Verification and References`):
      1. `docs/decisions/0001-modular-monorepo-service-ownership.md` — Coarse-grained modular Gradle monorepo (`settings.gradle.kts` modules), strict per-service database/Flyway/repository/authorization boundaries, `contracts/`-first shared boundaries, and `make architecture` enforcement.
      2. `docs/decisions/0002-kotlin-micronaut-jvm25-runtime.md` — Pinned toolchain (JVM 25, Kotlin 2.4.21, Micronaut Platform 5.2.7, Gradle 9.9.1), `com.subhrodip` / `com.subhrodip.placementportal.<service>` coordinates, explicit import discipline (`make imports`), and strict Kotlin boundary (`make kotlin-migration-strict`).
      3. `docs/decisions/0003-openspec-contract-first-and-evidence-gates.md` — OpenSpec authoritative spec/task tracker (`openspec/`), contract-first change ordering, mandatory two-stage pre-task baseline evidence and post-task verification gates, and iterative review closure without waived valid findings.
      4. `docs/decisions/0004-fail-closed-security-and-privacy-authority.md` — Fail-closed trust boundaries, Keycloak issuer+subject+audience+JWKS enforcement, `MFA_ASSURANCE_SOURCE=authenticator-backed` outside local profile (`synthetic-test-only` strictly local), institution scoping, append-only audit/outbox correlation, synthetic-data-only discipline, and GDPR/DPDP privacy workflows (`make security-config`, `make security-matrix`, `make privacy`).
      5. `docs/decisions/0005-locked-python-tooling-and-hermetic-ci.md` — Isolated Python 3.13 `portal-tools` in `tools/` managed via `uv --locked`, and separation between Docker-free gates (`make check`) and Docker-backed CI/reliability gates (`make ci`, `make full-verification`, `make recovery-evidence`).
    - Ensure zero trailing whitespace and correct relative links (`../architecture.md`, `../../contracts/`, `../../Makefile`, etc.).
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Verify all six files exist under `docs/decisions/`, conform to the ADR structure, contain zero fabricated symbols/versions/paths, and have zero broken relative Markdown links via a Python relative-link checker across `docs/decisions/*.md`.
    - Run `make format`, `make security-config`, and `uv run --project tools --locked python -m portal_tools.checks.domain_docs`, and record outputs before marking `[x]`.

- [ ] 4.2 Author `docs/governance.md` and `docs/changelog.md`, and update `docs/README.md` as the steering index while preserving `security_config.py` and `domain_docs.py` anchors
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Read `docs/README.md`, `docs/progress.md`, `docs/orchestration.md`, `openspec/changes/prepare-foss-repository/design.md` (Rule Migration Mapping table), and `git show "$(git log -n 1 --diff-filter=AMCR --format=%H -- .serena/memories/memory_maintenance.md):.serena/memories/memory_maintenance.md"` (to verify exact progressive-discovery documentation principles being migrated).
    - Run `make security-config` and `uv run --project tools --locked python -m portal_tools.checks.domain_docs` and verify `docs/operations.md` and all service `README.md` files checked by those tools are untouched.
    - Halt and resolve if any required anchor or pre-existing doc check fails; keep `[ ]` unchecked until green.
  - **Implementation Scope**:
    - Create `docs/governance.md` covering:
      - `ohbus` maintainer stewardship (`@ohbus/maintainers`), release & branch expectations, and required GitHub organization/repository configuration notes (Private Vulnerability Reporting enabled, `@ohbus/maintainers` team configured).
      - GNU AGPL-3.0 (`AGPL-3.0-only`) licensing obligations for network-deployed modifications and inbound PRs.
      - Review closure standard (iterative review/fix/re-verify until zero valid blocking/required findings remain; no silent waivers) and security/vulnerability escalation rules (linking `../.github/SECURITY.md` and `../.github/CODE_OF_CONDUCT.md`).
      - **Progressive-Discovery Documentation Standards** (migrated cleanly from `.serena/memories/memory_maintenance.md` without Serena/tool-specific prefixes): short directional `README.md` steering files per directory, dense durable architectural invariants in `docs/` instead of volatile line-level trivia, no parallel task/status ledgers outside `openspec/`, and mandatory documentation alignment when contracts or behavior change.
    - Create `docs/changelog.md` using Keep a Changelog format (`[Unreleased]` section summarizing repository baseline and FOSS governance preparation aligned with OpenSpec milestones, plus version comparison/milestone guidance).
    - Update `docs/README.md` as the concise steering index linking `architecture.md`, `development.md`, `operations.md`, `error-handling.md`, `orchestration.md`, `progress.md`, `platform-access.md`, `privacy-operations.md`, `decisions/README.md`, `governance.md`, and `changelog.md`.
    - Do NOT modify `docs/operations.md` or any `services/*/README.md` file.
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Verify `docs/README.md`, `docs/governance.md`, and `docs/changelog.md` have zero trailing whitespace, zero references to `AGENTS.md` or `.serena/`, and valid relative links (checking existing `docs/` and root targets now, and noting planned Task 5.1 `.github/` targets if referenced).
    - Run `make format`, `make security-config`, `uv run --project tools --locked python -m portal_tools.checks.domain_docs`, and `make openspec`.
    - Confirm `git diff docs/operations.md services/` is empty, and record all command outputs before marking `[x]`.

## 5. GitHub Community Health Files, Templates, and Ownership (`.github/`)

- [ ] 5.1 Add `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, `.github/SUPPORT.md`, and `.github/CODEOWNERS`
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - List `.github/` (`ls -la .github .github/workflows`) and read `.github/README.md` to confirm existing automation layout (`workflows/README.md`, `workflows/ci.yml`) and absence of the four target files.
    - Verify `settings.gradle.kts` and top-level directories (`contracts/`, `services/`, `libs/`, `build-logic/`, `infra/`, `tools/`, `docs/`, `openspec/`, `.github/`) so `.github/CODEOWNERS` paths match actual repository paths 1:1.
    - Confirm no personal email addresses exist in `design.md` or will be introduced; verify repository slug `ohbus/placement-portal-backend` and team handle `@ohbus/maintainers`.
    - Halt and resolve if `.github/workflows/ci.yml` would be touched or if any `CODEOWNERS` path does not exist; keep `[ ]` unchecked until confirmed.
  - **Implementation Scope**:
    - Create `.github/SECURITY.md`:
      - Direct vulnerability reporters exclusively to **GitHub Private Vulnerability Reporting** (`https://github.com/ohbus/placement-portal-backend/security/advisories/new`) with zero personal email addresses.
      - Explicitly prohibit disclosing security vulnerabilities in public GitHub issues, discussions, or pull requests.
      - Define supported branches/versions (`master` / active release line), in-scope components (`services/`, `libs/`, `contracts/`, `infra/`, `tools/`, `.github/workflows/`), initial acknowledgment/triage response expectations, and mandatory synthetic-data-only reproduction steps (never real institutional PII, student/employer records, tokens, or credentials).
    - Create `.github/CODE_OF_CONDUCT.md`:
      - Adopt **Contributor Covenant v2.1** for `ohbus/placement-portal-backend`, designating `@ohbus/maintainers` as enforcement maintainers and directing enforcement/conduct reports through private maintainer channels (GitHub private security/maintainer contact without exposing personal emails).
    - Create `.github/SUPPORT.md`:
      - Route setup, architecture, and operational questions to `../docs/README.md`, `../docs/development.md`, `../docs/operations.md`, and `../openspec/`; route bugs and feature requests to GitHub Issue Forms; and redirect security vulnerabilities strictly to `SECURITY.md`.
    - Create `.github/CODEOWNERS`:
      - Assign `@ohbus/maintainers` for default (`*`) and explicit critical repository paths (`/LICENSE`, `/README.md`, `/CONTRIBUTING.md`, `/.github/`, `/contracts/`, `/services/`, `/libs/`, `/build-logic/`, `/infra/`, `/tools/`, `/docs/`, `/openspec/`).
    - Do NOT modify `.github/workflows/ci.yml` or `.github/workflows/README.md`.
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Confirm every path referenced in `.github/CODEOWNERS` exists in the repository and contains valid GitHub CODEOWNERS syntax (`@ohbus/maintainers`).
    - Confirm zero personal email addresses (`@` only in `@ohbus/maintainers` or `@...` GitHub handles / standard examples if any, zero `mailto:` personal addresses) appear in `.github/SECURITY.md` and `.github/CODE_OF_CONDUCT.md`.
    - Because `portal_tools.checks.format` skips dot-directories (`.github/`), run an explicit Python trailing-whitespace check across all files under `.github/` AND validate all relative Markdown links across `.github/*.md`, root `README.md`, `CONTRIBUTING.md`, and `docs/governance.md`.
    - Run `make format` and record all outputs before marking `[x]`.

- [ ] 5.2 Add `.github/PULL_REQUEST_TEMPLATE.md` and `.github/ISSUE_TEMPLATE/{config.yml,bug_report.yml,feature_request.yml}`, and update `.github/README.md`
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Read `.github/README.md`, `settings.gradle.kts` (exact module/service list for `bug_report.yml` component dropdown), and `openspec/changes/prepare-foss-repository/design.md` Section 5.
    - Confirm `.github/PULL_REQUEST_TEMPLATE.md` and `.github/ISSUE_TEMPLATE/` do not yet exist (`test ! -e .github/PULL_REQUEST_TEMPLATE.md && test ! -e .github/ISSUE_TEMPLATE`).
    - Verify `pyyaml` (`yaml.safe_load`) is available via `uv run --project tools --locked python -c 'import yaml; print(yaml.__version__)'`.
    - Halt and resolve if any service list discrepancy or YAML tooling error occurs; keep `[ ]` unchecked until resolved.
  - **Implementation Scope**:
    - Create `.github/PULL_REQUEST_TEMPLATE.md` requiring:
      - Summary & OpenSpec reference (change name + exact task IDs, or justification if non-behavioral).
      - Pre-Implementation Baseline Evidence & Post-Implementation Verification Evidence summaries.
      - Impact assessment checkboxes (`contracts/`, authorization & tenant scope, MFA & audit correlation, idempotency, database migrations, docs & OpenSpec alignment).
      - Security & Privacy Gate checkboxes (fail-closed behavior verified, explicit Java/Kotlin imports via `make imports`, synthetic data only).
      - Local Verification Gate status (`make format`, `make imports`, `make openspec`, `make check`, `make ci`, and `tools/` `uv` checks).
      - GNU `AGPL-3.0-only` inbound contribution and synthetic-data attestation.
    - Create `.github/ISSUE_TEMPLATE/config.yml` with `blank_issues_enabled: false` and `contact_links` for Documentation & Support (linking `https://github.com/ohbus/placement-portal-backend/blob/HEAD/.github/SUPPORT.md`; `master` / `HEAD` resolves reliably on GitHub's default branch) and Security Vulnerabilities (linking `https://github.com/ohbus/placement-portal-backend/security/advisories/new`).
    - Create `.github/ISSUE_TEMPLATE/bug_report.yml` (GitHub Issue Form YAML) capturing affected component dropdown (all 11 services, `platform-runtime`, `libs/errors`, `infra/migration-runner`, `contracts/`, `infra/`, `tools/`, `docs/`), OpenSpec spec/contract reference, reproduction steps, expected vs. actual behavior, `make doctor` toolchain/environment output, and mandatory synthetic-data-only confirmation checkbox.
    - Create `.github/ISSUE_TEMPLATE/feature_request.yml` (GitHub Issue Form YAML) capturing problem statement, proposed behavior, affected `contracts/`/`services/`, tenant/authorization/audit/privacy impact, OpenSpec alignment checkbox, and `AGPL-3.0-only` + synthetic-data confirmation.
    - Update `.github/README.md` as a concise steering guide indexing both CI workflows (`workflows/`) and the `.github/` community health files, `CODEOWNERS`, PR template, and issue forms.
    - Do NOT modify `.github/workflows/ci.yml` or `.github/workflows/README.md`.
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - Parse all `.github/ISSUE_TEMPLATE/*.yml` files with `uv run --project tools --locked python -c 'import glob, yaml; [yaml.safe_load(open(p, encoding="utf-8")) for p in sorted(glob.glob(".github/ISSUE_TEMPLATE/*.yml"))]; print("issue templates YAML valid")'` and assert `config.yml` sets `blank_issues_enabled is False`.
    - Run an explicit Python trailing-whitespace check across all files under `.github/` (`.github/README.md`, `.github/PULL_REQUEST_TEMPLATE.md`, `.github/ISSUE_TEMPLATE/*`, `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, `.github/SUPPORT.md`, `.github/CODEOWNERS`).
    - Verify all relative Markdown links inside `.github/README.md` and `.github/PULL_REQUEST_TEMPLATE.md` resolve on disk.
    - Run `make format` and `make openspec`, and record all outputs before marking `[x]`.

## 6. Integrated Repository Verification and FOSS Readiness Sign-Off

- [ ] 6.1 Execute integrated repository-wide verification, validate root minimalism and parallel-change isolation, and record final FOSS readiness evidence
  - **Pre-Implementation Evidence & Verification (Required BEFORE starting implementation)**:
    - Confirm tasks `1.1` through `5.2` are all implemented and marked `[x]` with recorded pre-task and post-task evidence.
    - Run `git status --short` and `git diff --stat` to verify the complete change footprint matches `openspec/changes/prepare-foss-repository/design.md` with zero unintended modifications in `services/`, `contracts/`, `infra/`, `tools/src/`, `.github/workflows/`, `.agents/skills/`, `.githooks/`, or `openspec/changes/ci-cd-ghcr-distroless-security-sonar/`.
    - Halt and resolve if any earlier task lacks verified `[x]` completion or if out-of-scope files were modified; keep `[ ]` unchecked until resolved.
  - **Implementation Scope**:
    - Integrated verification and cross-artifact audit only; fix only minor formatting/link discrepancies discovered in in-scope FOSS governance/documentation files if needed (and re-run all affected checks after any edit).
  - **Post-Implementation Verification & Evidence (Required BEFORE marking `[x]`)**:
    - **Root minimalism & hygiene check**: Verify root prose/legal files consist strictly of `README.md`, `CONTRIBUTING.md`, and `LICENSE`; confirm `AGENTS.md`, `.serena/`, `GEMINI.md`, and `CLAUDE.md` are absent; confirm `build-logic/bin/` does not appear in `git status --short`; confirm zero tracked references to `AGENTS.md` or `.serena/` outside `openspec/changes/prepare-foss-repository/`.
    - **Preservation & isolation check**: Confirm `.agents/skills/`, `.githooks/`, `.github/workflows/`, `docs/operations.md`, service `README.md` files, and `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` are completely untouched.
    - **Dot-directory whitespace & YAML/JSON check**: Run explicit Python trailing-whitespace check across `.github/` and `.gitignore`, re-verify `services/admin-service/frontend/package.json`, `tools/pyproject.toml`, and `.github/ISSUE_TEMPLATE/*.yml`.
    - **Repository-wide relative Markdown link check**: Run a Python verification script checking all relative Markdown links across root `README.md`, `CONTRIBUTING.md`, `docs/**/*.md`, `.github/**/*.md`, and `openspec/changes/prepare-foss-repository/**/*.md` resolve to existing files/directories on disk.
    - **Authoritative toolchain & repository gates**: Run and record passing outputs for:
      - `uv lock --check --project tools`
      - `uv run --directory tools --locked ruff check .`
      - `uv run --project tools --locked pytest tools/tests/`
      - `make format`
      - `make security-config`
      - `uv run --project tools --locked python -m portal_tools.checks.domain_docs`
      - `make openspec`
      - `make check`
      - Optional Docker-backed gate: check if Docker daemon is reachable (`docker info >/dev/null 2>&1`) and run `make ci` if available, or explicitly record Docker-free verification scope if Docker daemon is unavailable.
    - Record all observed pass counts, commands, and GitHub admin follow-up items (enabling Private Vulnerability Reporting and ensuring `@ohbus/maintainers` team exists on GitHub) before marking `[x]`.

## Workflow follow-up

- Run iterative Ponytail review closure across all modified/added governance, licensing, documentation, `.github/`, and OpenSpec files; critically assess and resolve every valid Must/Should finding and re-review until ship-ready with zero waived valid findings.
- Commit verified implementation and OpenSpec chunks with focused conventional commit messages and record commit hashes plus verification outputs in the handoff.
- After PR approval and merge readiness, archive `prepare-foss-repository` via OpenSpec (`openspec archive prepare-foss-repository` / `openspec-archive-change`) so `openspec/specs/platform/foss-governance-and-documentation/spec.md` becomes the active baseline specification, and re-run `make openspec`.
