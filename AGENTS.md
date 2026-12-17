# Repository rules

These rules are mandatory for every change in this repository.

- OpenSpec is the source of truth. Update and validate the relevant OpenSpec
  proposal/spec/design/tasks before implementing behavior, and do not mark a
  task complete without its stated verification evidence.
- Use the Ponytail full workflow for every coding, review, refactor, and
  dependency decision: read callers and affected artifacts first, make the
  smallest complete change, and verify it. Run Ponytail review before handing
  off a material change.
- Delegation-first workflow: all implementation, refactor, and dependency work
  must be performed by subagents. Spawn as many concurrent subagents as
  necessary to parallelize independent in-scope work; close completed agents
  promptly and replace them with disjoint implementation, verification, or
  specification work. Never duplicate write scopes or assign overlapping
  edits. The orchestrator integrates their work and independently verifies the
  result. Every first-pass review and verification must use the Ponytail review
  skill.
- When spawning subagents, delegated workers must understand they are
  implementation/review workers, edit their assigned disjoint files directly,
  never require another delegation layer, never perform orchestration, and
  report paths/tests/findings to the parent; the parent alone orchestrates and
  independently verifies.
- After the parent independently verifies a meaningful implementation,
  specification, or documentation chunk, the parent SHALL commit that chunk
  with a focused conventional commit message. The handoff SHALL record the
  commit and verification checks, and a verified completed chunk SHALL NOT be
  left uncommitted.
- Review closure is normative and iterative: every Ponytail review finding is
  critically assessed, every valid Must/Should finding is fixed, and the
  connected implementation and specs are re-reviewed. Repeat that critical
  review/fix/review loop until Ponytail reports no valid Must/Should fixes and
  the result is ship-ready; never treat an unresolved valid finding as waived.
- Agents MUST NEVER resolve pull request review threads or comments (e.g., via
  `gh`, the GitHub API, or the GitHub UI).
- Security boundaries fail closed. Never fall back to email identity, a
  default tenant, an unscoped principal, cached allow decisions, anonymous
  access, permissive configuration, or a successful prior authorization when
  identity, scope, MFA, reason, validation, audit, or a required dependency is
  missing, stale, invalid, ambiguous, or unavailable.
- Java and Kotlin code uses imports for referenced packages and types. Fully
  qualified names are allowed only in package and import declarations. Run
  `make imports` and keep it passing.
- Keep all Gradle groups under `com.subhrodip` and all implementation/test
  packages under `com.subhrodip.placementportal.<service>`.
- Keep contracts, authorization, audit, idempotency, failure handling,
  tenant-scope behavior, tests, and documentation aligned with the OpenSpec
  change. Use synthetic data only.
