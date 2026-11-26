# Contributing

Thanks for contributing to Placement Portal Backend. This project is organized as a Gradle monorepo whose implementation, contracts, infrastructure, documentation, tests, and OpenSpec progress tracker evolve together.

## Before you start

Read:

1. [`docs/README.md`](docs/README.md) for the repository map and working agreements.
2. [`docs/architecture.md`](docs/architecture.md) for service ownership and boundaries.
3. [`docs/orchestration.md`](docs/orchestration.md) for dependency order and progress tracking.
4. The relevant capability spec under [`openspec/changes/bootstrap-india-hei-erp-mvp/specs/`](openspec/changes/bootstrap-india-hei-erp-mvp/specs/).

## Repository rules

- Treat OpenSpec, Ponytail full, and fail-closed security as hard repository
  rules. Review all affected OpenSpec artifacts with Ponytail review before
  implementation, make the smallest complete change, and verify the result;
  do not introduce a permissive fallback at a trust boundary.
- Keep business state inside its owning service under `services/`; never add cross-service SQL, shared persistence entities, or shared repositories.
- Put public REST, Kafka, JSON Schema, authorization, KPI, and SLO changes in `contracts/` before changing consumers or producers.
- Keep detailed documentation and orchestration under `docs/`. Each directory keeps a short `README.md` as a local steering document.
- Use UUIDs, UTC timestamps, institution scope, RFC 9457 problems, idempotency keys, audit events, and trace/correlation context at trust boundaries.
- Use imports for referenced Java/Kotlin packages and types; fully qualified package names are permitted only in `package` and `import` declarations. Run `make imports` when changing JVM source.
- Use synthetic data only. Never commit credentials, PII, document contents, local state, or generated build output.
- Keep future roadmap modules deferred unless their OpenSpec requirements are explicitly added.

## Local setup

```bash
make help
make doctor
make check
```

Use the documented local infrastructure and verification targets in [`docs/development.md`](docs/development.md) and [`docs/operations.md`](docs/operations.md). The pinned toolchain is Java 25, Kotlin 2.4.21, Gradle 9.9.1, and Micronaut Platform 5.2.7.

## Change workflow

1. Select or create an OpenSpec change before implementing behavior.
2. Update the relevant contract and capability spec first when behavior changes.
3. Implement in the owning service with focused tests and documentation.
4. Run the task's stated verification.
5. Mark the exact task checkbox in `openspec/changes/bootstrap-india-hei-erp-mvp/tasks.md` only after verification passes.
6. Open a pull request with the scope, tests, contract impact, migrations, telemetry impact, and task progress.

## Pull requests

PRs should be small enough to review and must include:

- a clear problem statement and affected service(s);
- tests or a written reason a test is not applicable;
- contract, authorization, audit, idempotency, failure, and tenant-scope impact;
- migration and rollback notes when state or contracts change;
- updated docs and OpenSpec task progress;
- confirmation that `make ci` passes.

Do not merge a task marked complete when only scaffolding exists or verification is still pending.

## Security

Do not report vulnerabilities in public issues. Use the repository's private security reporting channel when one is configured, and include reproduction steps without real credentials or personal data.
