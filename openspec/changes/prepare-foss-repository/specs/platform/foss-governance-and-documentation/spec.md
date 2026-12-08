# platform/foss-governance-and-documentation Specification

## Purpose

Defines the durable Free and Open Source Software (FOSS) licensing, minimal repository root hygiene, public contributor standards, centralized architecture and decision documentation, GitHub community health metadata, and pre-implementation/post-implementation OpenSpec task evidence gates for `ohbus/placement-portal-backend`.

## ADDED Requirements

### Requirement: GNU AGPL-3.0 FOSS licensing and package attribution
The repository SHALL be licensed under the GNU Affero General Public License v3.0 (`AGPL-3.0-only`) with aligned license metadata across the repository root, subproject package manifests, public documentation, and GitHub contribution templates. Package manifests for internal or workspace-only components SHALL retain their private/non-publishable markers alongside the `AGPL-3.0-only` license declaration.

#### Scenario: Root license and package manifests declare AGPL-3.0-only
- **WHEN** a contributor, downstream operator, or packaging tool inspects `LICENSE`, `services/admin-service/frontend/package.json`, and `tools/pyproject.toml`
- **THEN** `LICENSE` contains the full official text of the GNU Affero General Public License v3.0, `services/admin-service/frontend/package.json` declares `"license": "AGPL-3.0-only"` while preserving `"private": true` on `placement-portal-admin`, and `tools/pyproject.toml` declares `license = "AGPL-3.0-only"` while preserving `classifiers = ["Private :: Do Not Upload"]` on `portal-tools`

#### Scenario: Public documentation and templates align on GNU AGPL-3.0
- **WHEN** a user or contributor reads `README.md`, `CONTRIBUTING.md`, `docs/governance.md`, `.github/PULL_REQUEST_TEMPLATE.md`, or `.github/ISSUE_TEMPLATE/` forms
- **THEN** every license notice identifies GNU AGPL-3.0 (`AGPL-3.0-only`) as the governing license, inbound contributions are governed under `AGPL-3.0-only`, and no conflicting or permissive license claim is present

#### Scenario: Locked Python tooling stays coherent after license metadata update
- **WHEN** `uv lock --check --project tools` runs after updating `tools/pyproject.toml`
- **THEN** the lockfile check succeeds without drift or unpinned metadata errors

### Requirement: Minimal repository root and agent or IDE artifact hygiene
The repository root SHALL remain free of agent-specific instruction files and tool-specific memory directories while keeping root-level prose and legal files strictly limited to `README.md`, `CONTRIBUTING.md`, and `LICENSE`. Repository ignore rules SHALL suppress nested IDE build output directories and local agent/IDE state while preserving `.agents/skills/` for OpenSpec-aware tooling and `.githooks/` for local git verification.

#### Scenario: Internal agent and Serena artifacts are absent from version control
- **WHEN** the repository root and tracked file tree are inspected
- **THEN** `AGENTS.md`, `GEMINI.md`, `CLAUDE.md`, and the `.serena/` directory (including `.serena/.gitignore`, `.serena/project.yml`, `.serena/project.local.yml`, and `.serena/memories/memory_maintenance.md`) are absent from version control, and root prose/legal files consist strictly of `README.md`, `CONTRIBUTING.md`, and `LICENSE`

#### Scenario: Gitignore suppresses nested IDE binaries and local agent files
- **WHEN** a developer or IDE creates output inside `build-logic/bin/`, `services/<service>/bin/`, or any nested module `bin/` directory, or creates local `.serena/`, `AGENTS.local.md`, `GEMINI.md`, or `CLAUDE.md` files
- **THEN** `.gitignore` matches `**/bin/`, `.serena/`, `AGENTS.local.md`, `GEMINI.md`, and `CLAUDE.md` so those paths remain untracked in `git status` while existing ignore rules for Gradle, Node, Python tooling, and local secrets remain intact

#### Scenario: OpenSpec skills and local git hooks remain preserved
- **WHEN** `.agents/skills/` and `.githooks/` are inspected after repository cleanup
- **THEN** `.agents/skills/.openspec-target`, the `openspec-*` skill directories, and `.githooks/` (`README.md`, `pre-commit`, `pre-push`) remain intact and unmodified

### Requirement: Concise root README and actionable public contributor guide
The root `README.md` SHALL serve as a concise, directional OSS landing page, while `CONTRIBUTING.md` SHALL serve as the authoritative, actionable public engineering standard incorporating all durable contribution, security, coordinate, import, contract, and verification rules.

#### Scenario: Root README provides concise OSS orientation
- **WHEN** a visitor reads root `README.md`
- **THEN** it presents the project summary, pinned technology stack (Kotlin 2.4.21, Micronaut Platform 5.2.7, JVM 25, Gradle 9.9.1), GNU AGPL-3.0 license summary linked to `LICENSE`, canonical quick-start Make targets (`make help`, `make doctor`, `make check`, `make ci`, `make core-up`, `make core-verification`, `make full-verification`), a concise directory map, and links to `docs/README.md`, `CONTRIBUTING.md`, `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, and `.github/SUPPORT.md` without duplicating deep operational playbooks or internal migration ledgers

#### Scenario: Contributing guide codifies durable engineering and workflow rules
- **WHEN** a contributor reads `CONTRIBUTING.md`
- **THEN** it explicitly specifies OpenSpec as the source of truth (`make openspec`), mandatory pre-task baseline evidence and post-task verification gates, reading callers and affected artifacts before making the smallest complete change, iterative review closure until all valid Must/Should findings are fixed with zero waived findings, fail-closed security boundaries, explicit Java/Kotlin imports (`make imports`), strict Kotlin/JVM 25 compliance (`make kotlin-migration-strict`), `com.subhrodip` Gradle groups and `com.subhrodip.placementportal.<service>` packages, service-local persistence and `contracts/`-first API/event changes, synthetic-data-only hygiene, focused conventional commits, and required verification gates (`make format`, `make check`, `make ci`, and `tools/` `uv` checks)

#### Scenario: Non-compliant JVM coordinates, imports, or fail-open fallbacks violate contributor rules
- **WHEN** a change introduces a pre-canonical package coordinate outside `com.subhrodip.placementportal.<service>`, uses a fully qualified type reference outside `package` or `import` declarations, crosses service persistence boundaries, or falls back to email identity, a default tenant, an unscoped principal, cached allow decisions, anonymous access, permissive configuration, or a prior authorization when a required trust dependency is missing or invalid
- **THEN** `CONTRIBUTING.md` rules and automated repository gates (`make imports`, `make architecture`, `make security-config`, `make security-matrix`) reject the change rather than permitting a fallback

### Requirement: Architecture, decisions, governance, and changelog contained within docs
All detailed architectural documentation, numbered Architecture Decision Records (ADRs), project governance standards, progressive-discovery documentation conventions, and structured changelog history SHALL live under `docs/` with `docs/README.md` as the steering index. Directory-level `README.md` files SHALL remain short and directional, and all existing documentation anchors verified by automated security and domain-documentation checks SHALL remain intact.

#### Scenario: Docs index links architecture, decisions, governance, and changelog
- **WHEN** a contributor navigates to `docs/README.md`
- **THEN** it serves as a concise steering index linking `docs/architecture.md`, `docs/development.md`, `docs/operations.md`, `docs/error-handling.md`, `docs/orchestration.md`, `docs/progress.md`, `docs/platform-access.md`, `docs/privacy-operations.md`, `docs/decisions/README.md`, `docs/governance.md`, and `docs/changelog.md`

#### Scenario: Numbered ADRs document verified platform architecture decisions
- **WHEN** a maintainer or contributor inspects `docs/decisions/`
- **THEN** `docs/decisions/README.md` indexes five numbered ADRs (`0001-modular-monorepo-service-ownership.md`, `0002-kotlin-micronaut-jvm25-runtime.md`, `0003-openspec-contract-first-and-evidence-gates.md`, `0004-fail-closed-security-and-privacy-authority.md`, and `0005-locked-python-tooling-and-hermetic-ci.md`) recording context, decision, alternatives, and consequences aligned with the verified repository implementation

#### Scenario: Governance doc preserves progressive-discovery hygiene and stewardship rules
- **WHEN** a contributor reads `docs/governance.md` and `docs/changelog.md`
- **THEN** `docs/governance.md` defines `ohbus` maintainer stewardship, GNU AGPL-3.0 licensing and contribution terms, review/security escalation expectations, and the progressive-discovery documentation model (dense, durable invariants linked from short steering `README.md` guides without stale line-level trivia or parallel task ledgers outside OpenSpec), and `docs/changelog.md` records structured Keep a Changelog entries aligned with OpenSpec milestones

#### Scenario: Automated security-config and domain-doc anchors remain intact
- **WHEN** `make security-config` and `uv run --project tools --locked python -m portal_tools.checks.domain_docs` execute after documentation reorganization
- **THEN** all required anchors—including `MFA_ASSURANCE_SOURCE=authenticator-backed` in `docs/operations.md`, `services/gateway-service/README.md`, and `services/platform-access-service/README.md`, and the contract and domain references in `services/communication-service/README.md`, `services/audit-service/README.md`, and `services/analytics-service/README.md`—are preserved and both checks pass

### Requirement: Complete GitHub community health files and issue or PR templates
The `.github/` directory SHALL contain complete OSS community health files, maintainer ownership mappings, and structured issue and pull request templates aligned with `ohbus/placement-portal-backend` stewardship, GNU AGPL-3.0 licensing, synthetic-data hygiene, and OpenSpec traceability, while keeping `.github/README.md` concise and directional.

#### Scenario: Private vulnerability reporting and community standards are configured under dot-github
- **WHEN** a user or security researcher inspects `.github/SECURITY.md`, `.github/CODE_OF_CONDUCT.md`, `.github/SUPPORT.md`, and `.github/CODEOWNERS`
- **THEN** `.github/SECURITY.md` directs reporters exclusively to GitHub Private Vulnerability Reporting for `ohbus/placement-portal-backend` (forbidding public issue disclosure), lists supported versions and in-scope paths, states response expectations, and mandates synthetic-data-only reproduction steps; `.github/CODE_OF_CONDUCT.md` adopts Contributor Covenant v2.1 with `ohbus` maintainer enforcement; `.github/SUPPORT.md` directs support requests to `docs/README.md`, OpenSpec specs, and public issues while keeping security reports private; and `.github/CODEOWNERS` assigns `@ohbus/maintainers` across governance, `contracts/`, `services/`, `build-logic/`, `infra/`, `tools/`, `docs/`, `openspec/`, and `.github/`

#### Scenario: Issue and pull request forms enforce OpenSpec traceability and synthetic-data policy
- **WHEN** a contributor opens an issue or pull request using `.github/ISSUE_TEMPLATE/config.yml`, `.github/ISSUE_TEMPLATE/bug_report.yml`, `.github/ISSUE_TEMPLATE/feature_request.yml`, or `.github/PULL_REQUEST_TEMPLATE.md`
- **THEN** `config.yml` disables blank issues (`blank_issues_enabled: false`) and provides contact links for Support and Security Advisories, `bug_report.yml` and `feature_request.yml` require synthetic-data-only attestation and prompt for OpenSpec alignment on behavioral changes, and `PULL_REQUEST_TEMPLATE.md` requires OpenSpec change/task references, pre-task baseline evidence and post-task verification summaries, contract/authorization/tenant-scope/audit/idempotency/migration impact notes, verification gate status (`make format`, `make imports`, `make check`, `make ci`), and GNU AGPL-3.0 + synthetic-data confirmation

#### Scenario: GitHub steering guide indexes community health and CI automation
- **WHEN** a contributor reads `.github/README.md`
- **THEN** it succinctly indexes both GitHub automation workflows and the community health files and templates stored in `.github/`

### Requirement: Mandatory pre-implementation evidence and verification gate for OpenSpec tasks
Every OpenSpec change task SHALL enforce a fail-closed two-stage evidence gate: pre-implementation baseline evidence and precondition verification SHALL be collected and recorded before starting implementation of the task, and post-implementation verification evidence SHALL be collected and recorded before marking the task checkbox complete.

#### Scenario: Precondition check fails before implementation starts
- **WHEN** a contributor runs a task's pre-implementation evidence check and a required upstream artifact, baseline anchor, or precondition is missing or inconsistent
- **THEN** implementation of that task halts before modifying files, the missing precondition is reported, and the task checkbox remains incomplete (`[ ]`)

#### Scenario: Both pre-task and post-task evidence gates succeed
- **WHEN** a contributor executes a task's pre-implementation baseline check before editing, completes the bounded change, and executes the task's stated post-implementation verification checks with all assertions passing
- **THEN** both the observed pre-task baseline evidence and post-task verification evidence are recorded and the task checkbox MAY be marked complete (`[x]`)

#### Scenario: Verification fails or is skipped after implementation
- **WHEN** post-implementation verification fails, produces warnings that violate a gate, or has not been executed after the final edit
- **THEN** the task fails closed, the checkbox SHALL NOT be marked complete (`[x]`), and the failure is resolved and re-verified before completion

### Requirement: Zero trailing whitespace and validated Markdown, YAML, and OpenSpec integrity
All authored or modified documentation, `.github/` files, `.gitignore`, manifests, and OpenSpec artifacts SHALL contain zero trailing whitespace, valid syntax, and valid relative links, passing both `make format` (non-hidden text files) and an explicit dot-directory/dotfile check (`.github/` and `.gitignore`), plus tooling and OpenSpec validation.

#### Scenario: Trailing whitespace fails repository format validation
- **WHEN** any non-hidden UTF-8 text file contains trailing spaces or tabs and `make format` runs, or any file under `.github/` or `.gitignore` contains trailing spaces or tabs and the explicit dot-directory/dotfile trailing-whitespace check runs
- **THEN** `make format` (for non-hidden text files) or the explicit dot-directory/dotfile check (for `.github/` and `.gitignore`) exits non-zero and reports the offending file paths and line numbers

#### Scenario: Validated governance, documentation, and OpenSpec artifacts pass all gates
- **WHEN** `make format` (for non-hidden text files), the explicit dot-directory/dotfile trailing-whitespace check (for `.github/` and `.gitignore`), `make openspec` (`openspec validate --all --strict --no-interactive`), and `tools/` verification (`uv lock --check --project tools`, `uv run --directory tools --locked ruff check .`, `uv run --project tools --locked pytest tools/tests/`) run against the completed FOSS governance and documentation changes
- **THEN** every check passes with zero trailing whitespace across both non-hidden text files and `.github/` / `.gitignore`, valid YAML/JSON/Markdown structure, no broken relative links or stale references to removed `AGENTS.md` or `.serena/` files, and clean strict OpenSpec validation
