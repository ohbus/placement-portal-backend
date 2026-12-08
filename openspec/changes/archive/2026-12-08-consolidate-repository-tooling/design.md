# Design

## Layout and tooling

Use one non-published uv project under `tools/`, with `pyproject.toml`, `uv.lock`, and `.python-version`. Use Python 3.13 as the proposed host baseline and pin a common uv release in local setup instructions and CI. Keep source grouped by purpose as checks, delivery, frontend tooling, and infrastructure initialization. Keep focused parity tests under `tools/tests/`. Ignore `tools/.venv` and Python and Ruff caches, and exclude them from Docker build contexts.

Root Make recipes call `uv run --project tools --locked python ...` from the repository root. Callers elsewhere use resolved project and script paths and preserve the original command's working directory. Child Python processes use the active interpreter. Use the standard library for JSON, subprocesses, paths, and tests, with Ruff configured in `tools/pyproject.toml`. Use one locked YAML parser only where needed and test safe loading, alias policy, and scalar interpretation against the existing checks. Use CI's existing job boundaries and cache the tooling dependencies against the lock. Keep `make doctor` read-only and have it check uv availability without syncing the environment.

## Migration inventory

| Area | Work | Interfaces and evidence |
| --- | --- | --- |
| Host validation | Port all four Ruby scripts, move current Python checks and recovery tooling, and port the shell-based contract, privacy, security matrix, CI matrix, architecture, formatting, native capability, migration boundary, and domain documentation checks. | Make targets including `imports`, nested validators, OpenSpec assertions, Kotlin migration checks, docs, fixtures, and CI matrix validation. |
| Packaging and runtime verification | Port OCI, native and Docker artifact checks, packaging and evidence aggregation, the full verification runners, Compose configuration and package smoke checks, telemetry and KPI freshness, and the synthetic stack journey. Extract inline Python, Ruby and Node logic into the migrated commands. | Preserve Gradle locking, CLI and environment inputs, subprocess failures, exit status, artifact names, checksums, BOMs, Compose profiles, retries, correlation, timeouts, teardown and diagnostics. |
| Admin build tooling | Migrate the three frontend `.mjs` scripts for client generation, material checks, and runtime checks. | Resolve the uv project relative to the npm package and preserve npm script names, generated TypeScript and provenance, and build/runtime checks. Provision uv in every build environment that invokes these npm scripts. Angular, TypeScript, browser JavaScript and the Node-based OpenSpec CLI retain their native toolchains. |
| Container initialization | Port Postgres database and role initialization, Kafka topic creation, and MinIO bucket and policy initialization. | Keep Compose service names and dependencies. Use thin native launchers where the upstream image requires one, especially the Postgres init directory. Provision Python and required vendor clients in the relevant init execution environments with pinned build inputs. Preserve volume semantics and keep SQL in SQL. |
| Platform glue | Keep Make recipes, Git hook launchers, Gradle wrappers, Gradle build logic, workflow YAML, Dockerfiles and Compose as platform interfaces. Audit shell bodies in workflow YAML, recipes, and container entry points. Move first-party logic into Python where the caller already has an execution environment or the initialization plan supplies one. | Hooks continue to delegate to `make check` and `make ci`. Keep tool-native commands and minimal bootstrap glue close to their caller, including Dockerfile and Compose health probes in their current runtime environments. |

## Sequencing and rollback

Reconcile the in-progress Kotlin migration before changing overlapping script paths, Make targets, or workflows. For each batch, capture baseline outputs with synthetic inputs, migrate callers and live evidence references together, verify parity, and remove superseded source. Keep completed OpenSpec task evidence as a historical record and update active instructions and live fixture references that still drive verification. Delete a helper without porting only after tracing every caller and confirming it has no supported use.

Before a lifecycle-owning run starts or arms teardown, reject a Compose project name with existing resources and serialize concurrent verification runs using that name. Keep explicit fresh project names supported.

Move deployment-facing initialization last. Check the images' available clients, executable paths, entrypoint user, and volume behavior before choosing how they invoke Python. Use pinned build-time provisioning. Verify fresh and reused volumes before switching the default and avoid resetting existing volumes to roll back. Revert each batch as a unit with its callers and lock.
