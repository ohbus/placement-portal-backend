# Proposal

## Why

The `ohbus/placement-portal-backend` repository currently operates with internal, bootstrap-era conventions designed for an initial solo/agent-assisted build rather than public Free and Open Source Software (FOSS) stewardship. Five structural gaps prevent clean public release, clear legal terms, and frictionless community contribution:

1. **Missing FOSS license and inconsistent package metadata**: The repository root has no `LICENSE` file, and neither [`services/admin-service/frontend/package.json`](../../../services/admin-service/frontend/package.json) nor [`tools/pyproject.toml`](../../../tools/pyproject.toml) declares a software license. Without an explicit **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** grant, downstream institutions, contributors, and operators lack legal clarity—especially for network-deployed multi-tenant higher-education ERP services where AGPL-3.0 guarantees that modifications exposed over a network remain open source.
2. **Internal agent/IDE artifacts in the repository root**: Root `AGENTS.md` and `.serena/` (`.serena/.gitignore`, `.serena/project.yml`, `.serena/project.local.yml`, `.serena/memories/memory_maintenance.md`) encode internal subagent delegation mechanics, tool-specific memory graphs, and workflow orchestration rules that do not belong in a public OSS repository. Meanwhile, `.gitignore` only ignores `services/*/bin/` rather than `**/bin/` (leaving untracked IDE output such as `build-logic/bin/` visible in `git status`) and does not ignore `.serena/`, `AGENTS.local.md`, `GEMINI.md`, or `CLAUDE.md`. At the same time, `.agents/skills/` provides reusable OpenSpec skills and should be preserved for contributors using OpenSpec-aware tools.
3. **Oversized bootstrap `README.md` and incomplete public `CONTRIBUTING.md`**: Root [`README.md`](../../../README.md) currently mixes deep Compose operational semantics with internal migration tracking instead of serving as a concise, high-signal OSS entry point. Conversely, durable engineering rules—OpenSpec as source of truth, reading callers and affected artifacts before editing, making the smallest complete change, iterative review closure, fail-closed security boundaries, explicit Java/Kotlin imports (`make imports`), `com.subhrodip` / `com.subhrodip.placementportal.<service>` coordinates, synthetic-data-only hygiene, and `make check` / `make ci` verification—live inside `AGENTS.md` instead of public [`CONTRIBUTING.md`](../../../CONTRIBUTING.md) and [`docs/`](../../../docs/README.md).
4. **Missing centralized ADRs, governance, changelog, and `.github/` community health files**: Architectural rationales are implicit across specs and prose rather than captured as numbered Architecture Decision Records under `docs/decisions/`. The repository also lacks `docs/governance.md`, `docs/changelog.md`, and standard GitHub community health files (`SECURITY.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md`, `CODEOWNERS`, `PULL_REQUEST_TEMPLATE.md`, and `ISSUE_TEMPLATE/`) under `.github/`—files that should live in `.github/` rather than cluttering the repository root.
5. **No explicit pre-task evidence gate in OpenSpec execution**: Tasks currently emphasize post-implementation verification, but contributors and maintainers also need an explicit pre-implementation baseline evidence check so preconditions, target boundaries, and existing invariants (including checks enforced by `tools/src/portal_tools/checks/security_config.py` and `tools/src/portal_tools/checks/domain_docs.py`) are verified *before* edits begin.

## What Changes

### 1. FOSS Licensing (`AGPL-3.0-only`) and Package Metadata Alignment

- Add root `LICENSE` containing the full official text of the **GNU Affero General Public License v3.0** (`AGPL-3.0-only`).
- Update [`services/admin-service/frontend/package.json`](../../../services/admin-service/frontend/package.json) to declare `"license": "AGPL-3.0-only"` while preserving `"private": true` on `placement-portal-admin`.
- Update [`tools/pyproject.toml`](../../../tools/pyproject.toml) to declare `license = "AGPL-3.0-only"` (aligned with PEP 639 / Python packaging metadata) while preserving `classifiers = ["Private :: Do Not Upload"]` on `portal-tools`.
- Add clear GNU AGPL-3.0 license references across `README.md`, `CONTRIBUTING.md`, `docs/governance.md`, and `.github/` templates.

### 2. Minimal Root Layout and Agent/IDE Artifact Hygiene

- Delete root `AGENTS.md` and the entire `.serena/` directory (`.serena/.gitignore`, `.serena/project.yml`, `.serena/project.local.yml`, and `.serena/memories/memory_maintenance.md`).
- Ensure `GEMINI.md` and `CLAUDE.md` remain absent from version control.
- Update [`.gitignore`](../../../.gitignore) to:
  - Replace `services/*/bin/` with `**/bin/` so untracked `build-logic/bin/` and nested module/IDE `bin/` outputs are ignored consistently.
  - Ignore `.serena/`, `AGENTS.local.md`, `GEMINI.md`, and `CLAUDE.md`.
- **Preserve `.agents/skills/`** (`.agents/skills/.openspec-target` and `openspec-apply-change`, `openspec-archive-change`, `openspec-explore`, `openspec-propose`, `openspec-sync-specs`, `openspec-update-change`) so contributors working with OpenSpec-capable coding agents retain spec-driven workflow support.
- Keep the repository root strictly minimal for documentation and legal files (`README.md`, `CONTRIBUTING.md`, `LICENSE`) by placing GitHub community health files (`SECURITY.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md`, `CODEOWNERS`) under `.github/`.

### 3. Minimal `README.md` and Actionable `CONTRIBUTING.md`

- Streamline root [`README.md`](../../../README.md) into a concise, high-signal OSS landing page covering:
  - Project purpose and Kotlin 2.4.21 / Micronaut Platform 5.2.7 / JVM 25 / Gradle 9.9.1 monorepo overview.
  - GNU AGPL-3.0 license summary and link to `LICENSE`.
  - Canonical quick-start targets (`make help`, `make doctor`, `make check`, `make ci`, `make core-up`, `make core-verification`).
  - Navigation links to [`docs/README.md`](../../../docs/README.md), [`CONTRIBUTING.md`](../../../CONTRIBUTING.md), `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, and `.github/SUPPORT.md`.
- Upgrade [`CONTRIBUTING.md`](../../../CONTRIBUTING.md) into an actionable public contributor standard by incorporating every durable, non-agent engineering rule from `AGENTS.md`:
  - **OpenSpec source of truth**: Update and validate relevant proposal/spec/design/tasks (`make openspec`) before changing behavior; gather pre-task baseline evidence before starting and post-task verification evidence before checking off any task.
  - **Smallest complete change & iterative review closure**: Read callers and affected artifacts first, keep changes minimal and cohesive, critically assess every Must/Should review finding, and iterate fixes + re-review until ship-ready with zero waived valid findings.
  - **Fail-closed security boundaries**: Never fall back to email identity, a default tenant, an unscoped principal, cached allow decisions, anonymous access, permissive configuration, or a successful prior authorization when identity, scope, MFA, reason, validation, audit, or a required dependency is missing, stale, invalid, ambiguous, or unavailable.
  - **Language, imports, and coordinates**: Use explicit imports in Java and Kotlin (fully qualified names permitted only in `package` and `import` declarations, enforced by `make imports`), maintain strict Kotlin/JVM 25 compliance (`make kotlin-migration-strict`), keep all Gradle groups under `com.subhrodip`, and keep all implementation and test packages under `com.subhrodip.placementportal.<service>`.
  - **Service ownership & contracts**: Keep persistence, repositories, migrations, and service authorization inside the owning service under `services/`; place shared REST, Kafka, JSON Schema, error, authorization, KPI, and SLO contracts in `contracts/` first.
  - **Synthetic data, commits, and gates**: Use synthetic data only (never commit real PII, credentials, or document bytes), use focused conventional commits (`feat:`, `fix:`, `docs:`, `chore:`, `build:`, `ci:`, `refactor:`, `test:`), and pass `make format`, `make check`, `make ci`, and `tools/` `uv` checks (`uv lock --check --project tools`, `ruff`, `pytest`).

### 4. Centralized `docs/` Architecture, Decisions (ADRs), Governance, and Changelog

- Keep all detailed architectural specifications, decision records, governance, and release history inside `docs/`, updating [`docs/README.md`](../../../docs/README.md) as the steering index.
- Create `docs/decisions/` with an index (`docs/decisions/README.md`) and five numbered ADRs reflecting verified repository architecture:
  - `docs/decisions/0001-modular-monorepo-service-ownership.md`: Coarse-grained modular Gradle monorepo with strict per-service database/authorization ownership and `contracts/`-only shared API/event boundaries.
  - `docs/decisions/0002-kotlin-micronaut-jvm25-runtime.md`: Kotlin 2.4.21, Micronaut Platform 5.2.7, Gradle 9.9.1, JVM 25 target, explicit import discipline, and `com.subhrodip.placementportal.<service>` coordinates.
  - `docs/decisions/0003-openspec-contract-first-and-evidence-gates.md`: OpenSpec as the authoritative change tracker with contract-first ordering, pre-task baseline evidence, post-task verification, and iterative review closure.
  - `docs/decisions/0004-fail-closed-security-and-privacy-authority.md`: Fail-closed trust boundaries, Keycloak issuer+subject identity, institution scoping, MFA assurance, audit/outbox pairing, and GDPR/DPDP privacy authority.
  - `docs/decisions/0005-locked-python-tooling-and-hermetic-ci.md`: Isolated Python 3.13 `portal-tools` in `tools/` managed via `uv --locked`, alongside Docker-free (`make check`) and Docker-backed (`make ci`) verification gates.
- Create `docs/governance.md` documenting `ohbus` maintainer stewardship, GNU AGPL-3.0 licensing and contribution terms, progressive-discovery documentation standards preserved from `.serena/memories/memory_maintenance.md` (dense, durable invariants with steering `README.md` links and no parallel task ledgers), and security/review escalation rules.
- Create `docs/changelog.md` establishing structured OSS changelog tracking following Keep a Changelog conventions aligned with OpenSpec milestones.
- Explicitly preserve all existing documentation anchors verified by `tools/src/portal_tools/checks/security_config.py` (`MFA_ASSURANCE_SOURCE=authenticator-backed` in `docs/operations.md`, `services/gateway-service/README.md`, and `services/platform-access-service/README.md`) and `tools/src/portal_tools/checks/domain_docs.py` (contract references in `services/communication-service/README.md`, `services/audit-service/README.md`, and `services/analytics-service/README.md`).

### 5. Complete GitHub OSS Community Health Files and Templates (`.github/`)

- Update [`.github/README.md`](../../../.github/README.md) to reflect community health files and issue/PR templates alongside CI automation.
- Add `.github/SECURITY.md`: Directs reporters to GitHub Private Vulnerability Reporting for `ohbus/placement-portal-backend`, defines supported branches/versions and in-scope assets, establishes response expectations, and mandates synthetic-data-only reproduction steps.
- Add `.github/CODE_OF_CONDUCT.md`: Adopts Contributor Covenant v2.1 with `ohbus` maintainer enforcement and reporting details.
- Add `.github/SUPPORT.md`: Guides users and contributors to documentation, OpenSpec specs, issue trackers, and private security channels.
- Add `.github/CODEOWNERS`: Defines `ohbus` ownership across root governance, `contracts/`, `services/`, `build-logic/`, `infra/`, `tools/`, `docs/`, `openspec/`, and `.github/`.
- Add `.github/PULL_REQUEST_TEMPLATE.md`: Requires OpenSpec change/task references, pre-task baseline evidence and post-task verification summary, contract/authorization/tenant-scope/audit/idempotency/migration impact, `make format` / `make imports` / `make check` / `make ci` status, and AGPL-3.0 + synthetic-data attestation.
- Add `.github/ISSUE_TEMPLATE/config.yml` (disabling blank issues and linking Support and Security Advisories), `.github/ISSUE_TEMPLATE/bug_report.yml`, and `.github/ISSUE_TEMPLATE/feature_request.yml` (prompting OpenSpec alignment for behavioral proposals).

### 6. Mandatory Pre-Implementation Evidence and Verification Gate in OpenSpec Tasks

- Require every task in `openspec/changes/prepare-foss-repository/tasks.md`—and codify as a normative repository standard in `platform/foss-governance-and-documentation`—to include and satisfy:
  1. **Pre-task evidence & precondition check** *before* implementation begins (confirming baseline file state, referenced symbols/paths, and upstream invariants).
  2. **Post-task verification check** *before* marking the task complete (confirming format, OpenSpec validation, cross-references, and affected repository gates pass).

## Capabilities

### New Capabilities

- `platform/foss-governance-and-documentation`: Governs GNU AGPL-3.0 licensing and package metadata alignment, minimal root layout, agent/IDE file removal and `.gitignore` coverage, concise `README.md`, actionable `CONTRIBUTING.md`, `docs/`-contained ADRs (`docs/decisions/`), `docs/governance.md`, and `docs/changelog.md`, `.github/` community health files and issue/PR templates, preservation of `.agents/skills/` and `security_config.py`/`domain_docs.py` invariants, and mandatory pre-task baseline evidence + post-task verification gates.

### Modified Capabilities

- None. Existing `platform/local-development-and-delivery` is intentionally left untouched to avoid conflicting with the parallel `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` change.

## Impact

- **Repository Root & Hygiene**:
  - Adds `LICENSE` (`AGPL-3.0-only`).
  - Rewrites `README.md` and `CONTRIBUTING.md`.
  - Updates `.gitignore` (`**/bin/`, `.serena/`, `AGENTS.local.md`, `GEMINI.md`, `CLAUDE.md`).
  - Removes `AGENTS.md` and `.serena/` (`.serena/.gitignore`, `.serena/project.yml`, `.serena/project.local.yml`, `.serena/memories/memory_maintenance.md`).
- **Package Manifests**:
  - Updates `services/admin-service/frontend/package.json` (`"license": "AGPL-3.0-only"`, preserving `"private": true`).
  - Updates `tools/pyproject.toml` (`license = "AGPL-3.0-only"`, preserving `"Private :: Do Not Upload"`).
- **Documentation (`docs/`)**:
  - Updates `docs/README.md`.
  - Adds `docs/decisions/README.md`, `docs/decisions/0001-modular-monorepo-service-ownership.md` through `0005-locked-python-tooling-and-hermetic-ci.md`, `docs/governance.md`, and `docs/changelog.md`.
  - Preserves `docs/operations.md` and service `README.md` assertions required by `security_config.py` and `domain_docs.py`.
- **GitHub Community Health & Templates (`.github/`)**:
  - Updates `.github/README.md`.
  - Adds `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, `.github/SUPPORT.md`, `.github/CODEOWNERS`, `.github/PULL_REQUEST_TEMPLATE.md`, and `.github/ISSUE_TEMPLATE/{config.yml,bug_report.yml,feature_request.yml}`.
- **OpenSpec Specifications**:
  - Introduces `openspec/specs/platform/foss-governance-and-documentation/spec.md` via this change's delta spec, design, and tasks.
- **Untouched Areas & Parallel Isolation**:
  - Preserves `.agents/skills/`, `.githooks/`, `.github/workflows/`, `services/`, `contracts/`, `infra/`, `tools/src/`, and the parallel `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` change (`platform/local-development-and-delivery`).
- **Verification Gates**:
  - Verified against `make format` (zero trailing whitespace), `make openspec`, `make check`, and `tools/` `uv` checks (`uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, `uv run --project tools --locked pytest tools/tests/`).
