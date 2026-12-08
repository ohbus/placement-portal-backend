# Design

## Context

`ohbus/placement-portal-backend` is a Gradle 9.9.1 modular monorepo targeting JVM 25, Kotlin 2.4.21, and Micronaut Platform 5.2.7 across 11 domain/edge services, shared libraries (`libs/errors`, `services/platform-runtime`), an isolated migration runner (`infra/migration-runner`), versioned API/event/policy contracts (`contracts/`), Docker Compose and Keycloak/observability infrastructure (`infra/`, `compose.yaml`), and a locked Python 3.13 verification package (`tools/`, managed via `uv 0.12.17`). Motivation and scope are defined in [`proposal.md`](proposal.md); this document specifies the technical design, exact file boundaries, rule migration mappings, risks, and execution plan.

### Current Repository State and Tracked Artifacts

Inspection of the working tree and git index establishes the baseline constraints this design must respect:

- **Root & documentation layout**: Root currently tracks `README.md`, `CONTRIBUTING.md`, `AGENTS.md`, `.gitignore`, `.dockerignore`, `Makefile`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `compose.yaml`, `gradlew`, and `gradlew.bat`, with no `LICENSE` file. `docs/` contains `README.md`, `architecture.md`, `development.md`, `error-handling.md`, `operations.md`, `operations/`, `orchestration.md`, `platform-access.md`, `privacy-operations.md`, and `progress.md`, with no `docs/decisions/`, `docs/governance.md`, or `docs/changelog.md`.
- **Tracked internal agent/IDE files**:
  - `AGENTS.md` encodes 10 repository rules mixing durable engineering invariants (OpenSpec source of truth, smallest complete change, fail-closed security, explicit Java/Kotlin imports via `make imports`, `com.subhrodip` / `com.subhrodip.placementportal.<service>` coordinates, contract/audit/idempotency/tenant-scope alignment, synthetic-data-only hygiene) with internal multi-agent orchestration rules (Ponytail workflow/review invocation, subagent delegation rules, parent commit handoff).
  - `.serena/` tracks `.serena/.gitignore`, `.serena/project.yml`, and `.serena/memories/memory_maintenance.md` (alongside an ignored local `.serena/project.local.yml`). `git grep` confirms zero tracked references to `AGENTS.md` or `.serena` elsewhere in the repository.
- **Preserved agent skills and Git hooks**:
  - `.agents/skills/` tracks `.openspec-target` and six OpenSpec workflow skills (`openspec-apply-change`, `openspec-archive-change`, `openspec-explore`, `openspec-propose`, `openspec-sync-specs`, `openspec-update-change`).
  - `.githooks/` tracks `README.md`, `pre-commit` (`exec make check`), and `pre-push` (`exec make ci`).
- **Existing `.github/` state**: `.github/` currently contains only `.github/README.md`, `.github/workflows/README.md`, and `.github/workflows/ci.yml`. It lacks `SECURITY.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md`, `CODEOWNERS`, `PULL_REQUEST_TEMPLATE.md`, and `ISSUE_TEMPLATE/`.
- **Untracked parallel OpenSpec change**: `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` exists in the workspace as a parallel, in-flight change targeting `platform/local-development-and-delivery`. This change MUST NOT read, mutate, or conflict with its files or capability namespace.
- **Untracked IDE artifact**: `build-logic/bin/` appears as untracked in `git status --short` because `.gitignore` currently ignores `services/*/bin/` rather than `**/bin/`.
- **Existing verification tooling invariants**:
  - [`tools/src/portal_tools/checks/format.py`](../../../tools/src/portal_tools/checks/format.py) walks non-hidden directories (`dirnames[:] = [d for d in sorted(dirnames) if d not in SKIP_DIRS and not d.startswith(".")]`) and skips dotfiles (`if filename.startswith("."): continue`), failing on any `[ \t]+$` trailing whitespace in UTF-8 text files. Because `format.py` skips `.github/`, `.github/` files require an explicit check in addition to `make format`.
  - [`tools/src/portal_tools/checks/security_config.py`](../../../tools/src/portal_tools/checks/security_config.py) parses YAML/JSON security, OTLP, Compose, and Keycloak files and asserts literal string presence (`MFA_ASSURANCE_SOURCE=authenticator-backed`) in `docs/operations.md`, `services/gateway-service/README.md`, and `services/platform-access-service/README.md`, alongside OpenSpec specs under `openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/`.
  - [`tools/src/portal_tools/checks/domain_docs.py`](../../../tools/src/portal_tools/checks/domain_docs.py) verifies the presence of `services/communication-service/README.md`, `services/audit-service/README.md`, `services/analytics-service/README.md`, and five contract files, and validates regex anchors inside those three service READMEs (`notice.*replay`, `X-Access-Reason`, `PENDING.*SENT`, `contracts/authorization`, `contracts/kpi/catalog\.yaml`, `FRESH.*STALE.*NEVER`, `institution-scoped`, `MFA`, `append-only`, `contracts/audit/catalog\.yaml`, `contracts/privacy/v1`, `audit correlation`).
  - [`tools/pyproject.toml`](../../../tools/pyproject.toml) (`portal-tools`, `Private :: Do Not Upload`) and [`services/admin-service/frontend/package.json`](../../../services/admin-service/frontend/package.json) (`placement-portal-admin`, `"private": true`) both omit software license metadata. `tools/uv.lock` records dependencies for `portal-tools` and must pass `uv lock --check --project tools` in CI.

## Goals / Non-Goals

### Goals

- Establish unambiguous **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** licensing at the repository root (`LICENSE`) and align private package manifests (`services/admin-service/frontend/package.json`, `tools/pyproject.toml`) without altering their private/non-upload status.
- Maintain a minimal repository root containing only `README.md`, `CONTRIBUTING.md`, and `LICENSE` for prose/legal files, placing GitHub community health and template files under `.github/`.
- Remove internal-only agent/IDE files (`AGENTS.md`, `.serena/`) and expand `.gitignore` (`**/bin/`, `.serena/`, `AGENTS.local.md`, `GEMINI.md`, `CLAUDE.md`) while preserving `.agents/skills/` and `.githooks/`.
- Migrate every durable engineering rule from `AGENTS.md` and progressive-discovery documentation rule from `.serena/memories/memory_maintenance.md` into `CONTRIBUTING.md`, `docs/governance.md`, `docs/decisions/`, and `docs/README.md` with zero loss of invariants.
- Centralize architectural rationale and operational history inside `docs/` via `docs/decisions/README.md`, five numbered ADRs (`0001`–`0005`), `docs/governance.md`, and `docs/changelog.md`, while preserving all anchors required by `security_config.py` and `domain_docs.py`.
- Provide a complete `.github/` community health suite (`SECURITY.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md`, `CODEOWNERS`, `PULL_REQUEST_TEMPLATE.md`, `ISSUE_TEMPLATE/`).
- Isolate all specification changes under a new OpenSpec capability (`platform/foss-governance-and-documentation`) with zero overlap against `openspec/changes/ci-cd-ghcr-distroless-security-sonar/`.
- Enforce a mandatory two-stage **Pre-Implementation Evidence & Verification Gate** and **Post-Implementation Verification & Evidence Gate** for every OpenSpec task.

### Non-Goals

- Modifying Kotlin service source code, database migrations, `contracts/` schemas, `infra/` configurations, or `.github/workflows/ci.yml`.
- Modifying `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` or `openspec/specs/platform/local-development-and-delivery/`.
- Deleting `.agents/skills/` or `.githooks/`.
- Publishing `portal-tools` to PyPI or `placement-portal-admin` to npm (both remain private/internal workspace packages).
- Introducing a Contributor License Agreement (CLA), Developer Certificate of Origin (DCO) bot, or external personal email addresses into `SECURITY.md` or `CODE_OF_CONDUCT.md`.
- Rewriting `docs/operations.md` or service `README.md` files verified by `security_config.py` and `domain_docs.py`.

## Decisions

### 1. License Choice (`AGPL-3.0-only`) & Private-Package Manifest Alignment

- **Choice**:
  - Create root `LICENSE` containing the official verbatim text of the **GNU Affero General Public License v3.0** (SPDX `AGPL-3.0-only`).
  - Update [`services/admin-service/frontend/package.json`](../../../services/admin-service/frontend/package.json) to add `"license": "AGPL-3.0-only"` immediately after `"private": true` (preserving `"private": true` and all existing scripts/dependencies).
  - Update [`tools/pyproject.toml`](../../../tools/pyproject.toml) to add `license = "AGPL-3.0-only"` (PEP 639 SPDX string) while preserving `classifiers = ["Private :: Do Not Upload"]`, and verify `uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, and `uv run --project tools --locked pytest tools/tests/` continue passing without modifying `tools/uv.lock` (note: `tools/uv.lock` does not store the `license` metadata field for editable `portal-tools`).
  - Reference GNU AGPL-3.0 consistently in `README.md`, `CONTRIBUTING.md`, `docs/governance.md`, and `.github/PULL_REQUEST_TEMPLATE.md`.

- **Rationale**:
  - `placement-portal-backend` is a multi-tenant higher-education ERP platform primarily operated as a network service. `AGPL-3.0-only` ensures downstream operators who modify and expose the platform over a network must share their modifications under the same copyleft terms, closing the SaaS/network-use loophole present in standard GPL-3.0.
  - Using the explicit SPDX identifier `AGPL-3.0-only` across `package.json`, `pyproject.toml`, and documentation eliminates ambiguity over "or any later version" (`AGPL-3.0-or-later`).
  - Keeping `"private": true` and `"Private :: Do Not Upload"` prevents accidental registry publication while giving dependency/SBOM scanners (including CycloneDX generation in `make package-smoke`) valid license metadata.

- **Alternatives Considered**:
  - *Apache-2.0 or MIT*: Rejected because permissive licenses permit closed-source hosted forks of institutional placement infrastructure without contributing improvements back.
  - *GPL-3.0-only*: Rejected because network-hosted multi-tenant deployments do not trigger source distribution obligations under GPL-3.0.
  - *`license = { text = "AGPL-3.0-only" }` table or omitting `license` from private manifests*: Rejected because PEP 639 deprecates table-form license text in favor of SPDX expression strings in Python 3.13 / `hatchling` / `uv 0.12.17`, and omitting license metadata causes license/SBOM compliance scanners to flag the packages as `NOASSERTION` or unlicensed.

### 2. Root Minimalism via `.github/` Community Profile Placement

- **Choice**:
  - Keep the repository root limited to `README.md`, `CONTRIBUTING.md`, and `LICENSE` as human-facing prose and legal files.
  - Place `SECURITY.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md`, `CODEOWNERS`, `PULL_REQUEST_TEMPLATE.md`, and `ISSUE_TEMPLATE/` under `.github/`.
  - Maintain the following before/after root file inventory:

| Root File / Directory | Before | After | Rationale |
| :--- | :--- | :--- | :--- |
| `LICENSE` | Absent | Added (`AGPL-3.0-only`) | Required at root by GitHub license detection and FOSS conventions |
| `README.md` | Oversized bootstrap + Compose semantics + migration status | Streamlined OSS landing page | High-signal entry point with stack, license, `make` targets, and links |
| `CONTRIBUTING.md` | Partial rules + old bootstrap pointer | Complete public contributor standard | Consolidates durable `AGENTS.md` rules, OpenSpec gates, and checks |
| `AGENTS.md` | Tracked internal agent orchestration rules | Removed (`git rm`) | Internal multi-agent delegation rules do not belong in public root |
| `.serena/` | Tracked Serena config & memory guide | Removed (`git rm`) + `.gitignore`d | Tool-specific agent state; durable doc rule moved to `docs/governance.md` |
| `.agents/skills/` | Tracked OpenSpec skills | Preserved | Supports contributors using OpenSpec-aware coding tools |
| `.githooks/` | Tracked `pre-commit` / `pre-push` hooks | Preserved | Standard opt-in local quality gate delegating to `make check` / `make ci` |
| `.gitignore` | `services/*/bin/` only; no agent ignores | `**/bin/`, `.serena/`, `AGENTS.local.md`, `GEMINI.md`, `CLAUDE.md` | Hides `build-logic/bin/` and local agent scratch files |
| `SECURITY.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md`, `CODEOWNERS` | Absent | Placed in `.github/` | Keeps root minimal while satisfying GitHub Community Standards |

- **Rationale**:
  - GitHub natively detects and renders `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, `.github/SUPPORT.md`, `.github/CODEOWNERS`, `.github/PULL_REQUEST_TEMPLATE.md`, and `.github/ISSUE_TEMPLATE/` in the repository Security tab, Community Standards checklist, and issue/PR creation flows.
  - Keeping `README.md`, `CONTRIBUTING.md`, and `LICENSE` at root preserves immediate discoverability alongside root build descriptors (`build.gradle.kts`, `settings.gradle.kts`, `Makefile`, `compose.yaml`).

- **Alternatives Considered**:
  - *Placing `SECURITY.md`, `CODE_OF_CONDUCT.md`, and `SUPPORT.md` in root*: Rejected because it crowds the root directory with governance files that GitHub natively resolves from `.github/`.
  - *Moving `CONTRIBUTING.md` into `.github/`*: Rejected because root `CONTRIBUTING.md` is expected alongside `README.md` and `LICENSE` by contributors inspecting a repository checkout locally.

### 3. Selective Removal of Agent Files (`AGENTS.md`, `.serena/`) vs. Preservation of `.agents/skills/` and `.githooks/`

- **Choice**:
  - Remove `AGENTS.md` and the tracked `.serena/` directory (`.serena/.gitignore`, `.serena/project.yml`, `.serena/memories/memory_maintenance.md`), and remove untracked `.serena/project.local.yml` from the working tree.
  - Update `.gitignore` to replace `services/*/bin/` with `**/bin/` (catching `build-logic/bin/` and any nested module `bin/` output) and add `.serena/`, `AGENTS.local.md`, `GEMINI.md`, and `CLAUDE.md` so local agent files remain untracked if a contributor uses them locally.
  - Preserve `.agents/skills/` (`.openspec-target` and all six `openspec-*` skills) and `.githooks/` (`README.md`, `pre-commit`, `pre-push`).
  - Migrate every rule from `AGENTS.md` and `.serena/memories/memory_maintenance.md` into public documentation according to the exact mapping below so zero engineering constraints are lost:

| Source Rule (`AGENTS.md` / `.serena/`) | Classification | Target Public Location(s) | How Preserved / Adapted |
| :--- | :--- | :--- | :--- |
| `AGENTS.md` #1: OpenSpec is source of truth; update/validate proposal/spec/design/tasks before implementing; no completion without stated verification evidence | Durable engineering invariant | `CONTRIBUTING.md`, `docs/decisions/0003-openspec-contract-first-and-evidence-gates.md`, `.github/PULL_REQUEST_TEMPLATE.md` | Normative rule in `CONTRIBUTING.md` & ADR 0003 with explicit pre-task + post-task evidence gates |
| `AGENTS.md` #2: Ponytail full workflow — read callers and affected artifacts first, make the smallest complete change, verify it, review before handoff | Durable engineering principle (stripped of internal tool name) | `CONTRIBUTING.md`, `docs/decisions/0003-openspec-contract-first-and-evidence-gates.md`, `docs/governance.md` | Expressed in vendor-neutral engineering terms: inspect callers/specs first, make minimal cohesive changes, verify and review before handoff |
| `AGENTS.md` #3: Delegation-first subagent orchestration (concurrent subagents, disjoint write scopes, Ponytail review skill) | Internal agent-harness orchestration | Retired from public repo (not migrated to public rules) | Public contributors are human or bring their own tools; PR review expectations live in `CONTRIBUTING.md` & `docs/governance.md` |
| `AGENTS.md` #4: Delegated worker boundaries (edit disjoint files, no nested delegation/orchestration, report paths/tests/findings) | Internal agent-harness orchestration | Retired from public repo | Replaced by PR scope discipline ("small, single-purpose PRs") in `CONTRIBUTING.md` |
| `AGENTS.md` #5: Parent commits verified chunks with focused conventional commit message; handoff records commit & checks | Durable commit hygiene (adapted from parent-only mechanics) | `CONTRIBUTING.md`, `docs/governance.md` | Codified as focused conventional commits (`feat:`, `fix:`, `docs:`, etc.) with recorded verification checks |
| `AGENTS.md` #6: Normative iterative review closure — critically assess every Must/Should finding, fix valid findings, re-review until ship-ready; never waive valid findings | Durable review standard | `CONTRIBUTING.md`, `docs/decisions/0003-openspec-contract-first-and-evidence-gates.md`, `docs/governance.md` | Preserved in full: every valid blocking/required review finding must be fixed and re-verified before merge; no silent waivers |
| `AGENTS.md` #7: Security boundaries fail closed — never fall back to email identity, default tenant, unscoped principal, cached allow decisions, anonymous access, permissive config, or prior auth when identity, scope, MFA, reason, validation, audit, or required dependency is missing/stale/invalid/ambiguous/unavailable | Durable security invariant | `CONTRIBUTING.md`, `docs/decisions/0004-fail-closed-security-and-privacy-authority.md`, `.github/PULL_REQUEST_TEMPLATE.md` | Preserved verbatim in substance as an absolute security invariant and PR checklist item |
| `AGENTS.md` #8: Java and Kotlin code uses imports for referenced packages/types; FQN allowed only in `package` and `import` declarations; run `make imports` | Durable code standard | `CONTRIBUTING.md`, `docs/decisions/0002-kotlin-micronaut-jvm25-runtime.md`, `.github/PULL_REQUEST_TEMPLATE.md` | Preserved verbatim with `make imports` enforcement |
| `AGENTS.md` #9: Keep all Gradle groups under `com.subhrodip` and implementation/test packages under `com.subhrodip.placementportal.<service>` | Durable packaging coordinate invariant | `CONTRIBUTING.md`, `docs/decisions/0002-kotlin-micronaut-jvm25-runtime.md` | Preserved verbatim with package-boundary enforcement |
| `AGENTS.md` #10: Keep contracts, authorization, audit, idempotency, failure handling, tenant-scope behavior, tests, and documentation aligned with OpenSpec; use synthetic data only | Durable alignment & privacy invariant | `CONTRIBUTING.md`, `docs/decisions/0003-openspec-contract-first-and-evidence-gates.md`, `docs/decisions/0004-fail-closed-security-and-privacy-authority.md`, `.github/SECURITY.md`, `.github/PULL_REQUEST_TEMPLATE.md`, `.github/ISSUE_TEMPLATE/*.yml` | Preserved across contributor rules, PR checklist, and issue/security reporting forms |
| `.serena/memories/memory_maintenance.md`: Progressive discovery via steering links, dense durable invariants instead of volatile line-level notes or parallel task ledgers | Durable documentation principle (stripped of `mem:` / Serena tool commands) | `docs/governance.md`, `docs/README.md` | Codified as the repository documentation model: short steering `README.md` links, dense durable invariants, no volatile line-number notes or duplicate task trackers outside `openspec/` |

- **Rationale**:
  - Public FOSS contributors should not have to parse internal agent-harness instructions (`invoke_subagent`, `mem:` prefixes, `serena memories check`), which confuse onboarding and couple the repository to specific proprietary assistants.
  - Conversely, every substantive engineering rule in `AGENTS.md` (security fail-closed boundaries, import discipline, package coordinates, OpenSpec authority, iterative review closure, synthetic data) is essential for repository integrity and belongs in `CONTRIBUTING.md` and `docs/`.
  - Preserving `.agents/skills/` keeps the OpenSpec CLI skills operational without imposing internal agent orchestration rules on human contributors.

- **Alternatives Considered**:
  - *Leaving `AGENTS.md` and `.serena/` in place*: Rejected because it leaks internal multi-agent workflow scaffolding and IDE-local config into a public FOSS repository.
  - *Removing `.agents/skills/` as well*: Rejected because `.agents/skills/` contains standard OpenSpec spec-driven skills explicitly retained per project scope.

### 4. ADR Structure Under `docs/decisions/` & `docs/` Containment

- **Choice**:
  - Keep all deep architectural prose, decision records, governance, and release history inside `docs/` rather than creating root-level `GOVERNANCE.md`, `CHANGELOG.md`, or `adr/`.
  - Update [`docs/README.md`](../../../docs/README.md) as the single steering index linking to all core guides plus the new `decisions/README.md`, `governance.md`, and `changelog.md`.
  - Create `docs/decisions/README.md` as an ADR index table (ID, Title, Status, Scope) and five numbered ADRs grounded strictly in verified repository state:
    1. `docs/decisions/0001-modular-monorepo-service-ownership.md` — Coarse-grained modular Gradle monorepo (`settings.gradle.kts` modules), strict per-service database/repository/authorization boundaries under `services/`, shared schemas/contracts exclusively in `contracts/`, and `make architecture` enforcement.
    2. `docs/decisions/0002-kotlin-micronaut-jvm25-runtime.md` — Pinned toolchain (Java/JVM 25, Kotlin 2.4.21, Gradle 9.9.1, Micronaut Platform 5.2.7), `com.subhrodip` / `com.subhrodip.placementportal.<service>` coordinates, explicit import discipline (`make imports`), and strict Kotlin boundary (`make kotlin-migration-strict`).
    3. `docs/decisions/0003-openspec-contract-first-and-evidence-gates.md` — OpenSpec as authoritative specification and task tracker, contract-first change ordering (`contracts/` -> OpenSpec -> service code/tests -> docs), mandatory two-stage pre-task baseline evidence and post-task verification gates, and iterative review closure without waived valid findings.
    4. `docs/decisions/0004-fail-closed-security-and-privacy-authority.md` — Fail-closed trust boundaries (no email/default-tenant/cached-allow/anonymous/stale-dependency fallbacks), Keycloak issuer+subject+audience+JWKS enforcement, `MFA_ASSURANCE_SOURCE=authenticator-backed` non-local requirement (`synthetic-test-only` strictly local), institution scoping, append-only audit/outbox correlation, synthetic-data-only discipline, and GDPR/DPDP privacy workflows.
    5. `docs/decisions/0005-locked-python-tooling-and-hermetic-ci.md` — Isolated Python 3.13 `portal-tools` in `tools/` locked via `uv.lock` (`uv --locked`), strict separation between Docker-free local gates (`make check`) and Docker-backed CI/reliability gates (`make ci`, `make full-verification`, `make recovery-evidence`).
  - Use a uniform ADR template in each file: `# ADR-NNNN: <Title>`, metadata block (`Status: Accepted`, `Date`, `Scope`), `## Context`, `## Decision`, `## Consequences`, and `## Verification and References`.
  - Create `docs/governance.md` detailing `ohbus` maintainer stewardship, GNU AGPL-3.0 licensing and inbound contribution terms, release/review expectations, progressive-discovery documentation rules (short steering `README.md` files, dense durable invariants, no duplicate task trackers outside `openspec/`), and security/review escalation.
  - Create `docs/changelog.md` using Keep a Changelog format (`[Unreleased]` and milestone tracking aligned with OpenSpec changes).
  - **Preserve existing documentation anchors**: Do NOT modify `docs/operations.md` (contains `MFA_ASSURANCE_SOURCE=authenticator-backed` checked by `security_config.py`), `services/gateway-service/README.md`, `services/platform-access-service/README.md`, `services/communication-service/README.md`, `services/audit-service/README.md`, or `services/analytics-service/README.md` (checked by `domain_docs.py`).

- **Rationale**:
  - Centralizing ADRs, governance, and changelog inside `docs/` maintains root minimalism and honors `docs/README.md`'s existing rule ("Detailed documentation and implementation orchestration live here").
  - Explicit preservation of `security_config.py` and `domain_docs.py` anchors guarantees zero regression in `make security-config` and `make check`.

- **Alternatives Considered**:
  - *Placing `GOVERNANCE.md`, `CHANGELOG.md`, and `adr/` at the repository root*: Rejected to keep the root minimal (`README.md`, `CONTRIBUTING.md`, `LICENSE` only).
  - *Embedding decision records directly inside `docs/architecture.md`*: Rejected because `architecture.md` describes current target topology rather than immutable, dated architectural trade-offs and verification boundaries.

### 5. GitHub Issue Forms, PR Template, Security Policy, and `CODEOWNERS` Design

- **Choice**:
  - Update `.github/README.md` to remain a concise steering guide indexing both `.github/workflows/` and the community health/template files.
  - `.github/SECURITY.md`:
    - Directs vulnerability reporters exclusively to **GitHub Private Vulnerability Reporting** (`https://github.com/ohbus/placement-portal-backend/security/advisories/new`) and omits personal maintainer email addresses.
    - Explicitly prohibits disclosing security issues in public GitHub issues or pull requests.
    - Defines in-scope assets (`services/`, `libs/`, `contracts/`, `infra/`, `tools/`, `.github/workflows/`), supported branch policy (`master` / latest active release line), response expectations (initial acknowledgment and triage timeline targets), and mandatory synthetic-data-only reproduction steps (never real institutional PII, student records, or live credentials).
  - `.github/CODE_OF_CONDUCT.md`:
    - Adopts **Contributor Covenant v2.1** (`ohbus/placement-portal-backend`), referencing repository maintainers (`@ohbus/maintainers`) and GitHub private reporting/maintainer contact channels without committing personal email addresses.
  - `.github/SUPPORT.md`:
    - Routes architecture/setup questions to `../docs/README.md`, `../docs/development.md`, `../docs/operations.md`, and `../openspec/`; routes bugs and feature proposals to GitHub Issue Forms; and redirects security issues to `.github/SECURITY.md`.
  - `.github/CODEOWNERS`:
    - Assigns `@ohbus/maintainers` across default (`*`) and explicit critical ownership paths (`/LICENSE`, `/README.md`, `/CONTRIBUTING.md`, `/.github/`, `/contracts/`, `/services/`, `/libs/`, `/build-logic/`, `/infra/`, `/tools/`, `/docs/`, `/openspec/`).
  - `.github/PULL_REQUEST_TEMPLATE.md`:
    - Structured sections for:
      1. Summary & OpenSpec reference (change directory + exact task IDs).
      2. Pre-Implementation Baseline Evidence & Post-Implementation Verification Evidence summary.
      3. Impact Assessment checkboxes (contracts, authorization/tenant scope, MFA/audit correlation, idempotency, database migrations, docs/OpenSpec alignment).
      4. Security & Privacy Gate checklist (fail-closed verification, explicit imports / `make imports`, synthetic data only).
      5. Local Gate Results (`make format`, `make imports`, `make openspec`, `make check`, `make ci`, and `tools/` `uv` checks).
      6. `AGPL-3.0-only` license & synthetic-data attestation.
  - `.github/ISSUE_TEMPLATE/`:
    - `config.yml`: sets `blank_issues_enabled: false` and configures `contact_links` for Documentation & Support (pointing to `docs/README.md` / `.github/SUPPORT.md`) and Security Vulnerabilities (pointing to `https://github.com/ohbus/placement-portal-backend/security/advisories/new`).
    - `bug_report.yml`: YAML Issue Form capturing affected component/service (dropdown aligned with `settings.gradle.kts` modules + `contracts/` + `infra/` + `tools/`), OpenSpec spec/contract reference if known, reproduction steps, expected vs. actual behavior, environment/toolchain (`make doctor`), and mandatory synthetic-data-only confirmation checkbox.
    - `feature_request.yml`: YAML Issue Form capturing problem statement, proposed behavior, affected `contracts/`/`services/`, tenant/authorization/audit/privacy impact, OpenSpec alignment checkbox, and `AGPL-3.0-only` / synthetic-data confirmation.

- **Rationale**:
  - YAML Issue Forms enforce structured triage data and prevent accidental PII or public vulnerability disclosures better than free-form Markdown templates.
  - Using GitHub Private Vulnerability Reporting in `SECURITY.md` avoids exposing personal maintainer emails in public git history while providing an encrypted, auditable triage channel.
  - Aligning `PULL_REQUEST_TEMPLATE.md` directly with OpenSpec tasks, pre/post evidence, and `Makefile` gates turns `CONTRIBUTING.md` rules into an actionable review checklist.

- **Alternatives Considered**:
  - *Classic Markdown `.md` issue templates*: Rejected because GitHub does not enforce required dropdowns, checkboxes, or structured fields on Markdown templates.
  - *Allowing blank issues (`blank_issues_enabled: true`)*: Rejected because unstructured blank issues increase the risk of off-topic support requests or accidental public vulnerability reports.
  - *Hardcoding a personal maintainer email in `SECURITY.md` or `CODE_OF_CONDUCT.md`*: Rejected due to spam exposure, single-person bus factor, and stale contact risk.

### 6. Isolated OpenSpec Capability (`platform/foss-governance-and-documentation`) & Pre-Task Evidence Protocol

- **Choice**:
  - Create a dedicated OpenSpec capability spec at `openspec/changes/prepare-foss-repository/specs/platform/foss-governance-and-documentation/spec.md` (which archives into `openspec/specs/platform/foss-governance-and-documentation/spec.md`) rather than modifying `openspec/specs/platform/local-development-and-delivery/spec.md`.
  - Codify a mandatory **Three-Phase Task Execution Protocol** in both the capability spec and `openspec/changes/prepare-foss-repository/tasks.md`:
    1. **Pre-Implementation Evidence & Verification Gate** (executed *before* modifying files for a task): capture baseline file presence/absence, verify referenced paths/symbols and existing invariants (`security_config.py`, `domain_docs.py`, `uv lock --check --project tools`, `git status`), and confirm no overlap with parallel changes.
    2. **Implementation**: apply the smallest complete set of disjoint file additions, edits, or removals.
    3. **Post-Implementation Verification & Evidence Gate** (executed *before* marking a task `[x]`): verify zero trailing whitespace (including `.github/` files skipped by `format.py`), valid YAML/JSON/Markdown links, `make format`, `make openspec`, `make check`, and `tools/` `uv` checks where applicable.

- **Rationale**:
  - `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` actively targets `platform/local-development-and-delivery`. Introducing `platform/foss-governance-and-documentation` keeps both changes cleanly decoupled so either can be reviewed, merged, and archived in any order with zero spec merge conflicts.
  - Requiring pre-task baseline evidence prevents stale assumptions (such as broken anchors, lockfile drift, or missing paths) from being masked by implementation edits.

- **Alternatives Considered**:
  - *Adding FOSS governance requirements into `platform/local-development-and-delivery`*: Rejected because it creates guaranteed merge conflicts with `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` and conflates runtime/CI delivery with repository licensing and OSS governance.
  - *Post-implementation-only task checks*: Rejected because pre-existing baseline state and anchor integrity must be established before edits begin.

## Risks / Trade-offs

- **[Broken relative Markdown links across root, `docs/`, `docs/decisions/`, and `.github/`]** → Standardize relative links per directory depth (`docs/` from root, `../` from `docs/` or `.github/`, `../../` from `docs/decisions/`), and run an automated relative-link existence check across all added/modified Markdown files before marking tasks complete.
- **[`security_config.py` or `domain_docs.py` anchor regression]** → Do not edit `docs/operations.md` or any service `README.md` checked by those scripts; run `make security-config` and `uv run --project tools --locked python -m portal_tools.checks.domain_docs` both as pre-task baseline and post-task verification.
- **[`tools/pyproject.toml` `license = "AGPL-3.0-only"` failing `uv lock --check --project tools` or `hatchling` metadata validation]** → Test `uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, and `uv run --project tools --locked pytest tools/tests/` immediately after editing `tools/pyproject.toml`; confirm `tools/uv.lock` remains unchanged and valid under `uv 0.12.17` / Python 3.13.
- **[Accidental conflict with parallel `openspec/changes/ci-cd-ghcr-distroless-security-sonar/`]** → Restrict all OpenSpec artifacts to `openspec/changes/prepare-foss-repository/` (`platform/foss-governance-and-documentation`), leave `.github/workflows/ci.yml` and `platform/local-development-and-delivery` untouched, and verify `git status` shows `ci-cd-ghcr-distroless-security-sonar/` unmodified at pre-task and post-task gates.
- **[Stale references to deleted `AGENTS.md` or `.serena/`, or leftover untracked `.serena/project.local.yml`]** → Run `git grep` across the repository for `AGENTS.md` and `.serena`, delete `.serena/project.local.yml` alongside `git rm -r .serena`, and verify `.gitignore` ignores `.serena/`, `AGENTS.local.md`, `GEMINI.md`, and `CLAUDE.md`.
- **[`format.py` skips dot-directories (`.github/`), hiding trailing whitespace in `.github/` Markdown/YAML files]** → Run both `make format` and an explicit trailing-whitespace check (`[ \t]+$`) across `.github/` and `.gitignore` before completing `.github/` tasks.
- **[GitHub settings dependency for `@ohbus/maintainers` (`CODEOWNERS`) and Private Vulnerability Reporting (`SECURITY.md` / `config.yml`)]** → Document the exact required GitHub organization/repository toggles (`Private vulnerability reporting` enabled under Settings -> Code security, and `@ohbus/maintainers` team existence) in `docs/governance.md` and the final verification handoff so repository administrators confirm them upon public release.

## Migration Plan

1. **Phase 0 — Pre-Task Baseline Gate**:
   - Confirm `git status` baseline (`build-logic/bin/`, `openspec/changes/ci-cd-ghcr-distroless-security-sonar/`, `openspec/changes/prepare-foss-repository/`), verify zero tracked references to `AGENTS.md` or `.serena`, and run baseline `make format`, `make security-config`, `uv lock --check --project tools`, `uv run --project tools --locked python -m portal_tools.checks.domain_docs`, and `make openspec`.
2. **Phase 1 — OpenSpec Spec & Tasks Authoring + Validation**:
   - Complete `spec.md` (`platform/foss-governance-and-documentation`) and `tasks.md` (with pre-task and post-task verification gates per task) under `openspec/changes/prepare-foss-repository/`, and verify `make openspec` passes strictly.
3. **Phase 2 — Licensing, Manifests, and Root/Agent Hygiene**:
   - Add root `LICENSE` (`AGPL-3.0-only`).
   - Update `services/admin-service/frontend/package.json` and `tools/pyproject.toml` with `AGPL-3.0-only` while preserving private flags; verify `uv lock --check --project tools`, `ruff`, and `pytest` pass.
   - Update `.gitignore` (`**/bin/`, `.serena/`, `AGENTS.local.md`, `GEMINI.md`, `CLAUDE.md`) and remove `AGENTS.md` and `.serena/` (`git rm` + delete local `.serena/project.local.yml`), confirming `build-logic/bin/` no longer appears in `git status`.
4. **Phase 3 — Root Docs & Centralized `docs/` Architecture, ADRs, Governance, Changelog**:
   - Rewrite root `README.md` and `CONTRIBUTING.md`.
   - Update `docs/README.md` and author `docs/decisions/README.md`, `docs/decisions/0001`–`0005`, `docs/governance.md`, and `docs/changelog.md`.
   - Verify all `security_config.py`, `domain_docs.py`, and relative Markdown link checks pass.
5. **Phase 4 — `.github/` Community Health Files & Templates**:
   - Update `.github/README.md` and add `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, `.github/SUPPORT.md`, `.github/CODEOWNERS`, `.github/PULL_REQUEST_TEMPLATE.md`, and `.github/ISSUE_TEMPLATE/{config.yml,bug_report.yml,feature_request.yml}`.
   - Validate all `.github/` YAML syntax via Python `yaml.safe_load` (`portal_tools`), trailing whitespace across `.github/`, and relative links.
6. **Phase 5 — Full Repository Verification & Handoff**:
   - Run `make format`, `make openspec`, `make check`, `uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, and `uv run --project tools --locked pytest tools/tests/` (and `make ci` if Docker is available, or explicitly report Docker-free scope if not).
   - Confirm `openspec/changes/ci-cd-ghcr-distroless-security-sonar/` and `.agents/skills/` / `.githooks/` remain intact.

### Rollback Strategy

- All changes in this plan are documentation, configuration, license, and OpenSpec metadata files; no runtime Java/Kotlin sources, database schemas, or container definitions are altered.
- Before committing, any file addition, modification, or `git rm` deletion (`AGENTS.md`, `.serena/`) can be rolled back cleanly with `git restore --staged --worktree <path>` (or `git reset --hard` on an isolated branch). Ephemeral local-only `.serena/project.local.yml` does not need restoration if rolled back, as it was never tracked.
- After committing in logical chunks, any chunk can be reverted cleanly via `git revert <commit>` without affecting database state or parallel branches.
