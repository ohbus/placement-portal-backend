# platform/local-development-and-delivery Specification

## Purpose
Defines the locked Python repository tooling environment, verification gates, delivery lifecycle isolation, and container initialization behavior for local development and CI.

## Requirements

### Requirement: Repository verification uses a locked Python environment

Host-side Python tooling SHALL use a checked-in dependency lock and a declared interpreter version. Verification SHALL fail if the environment cannot be prepared from the lock. Python project files and generated environment state SHALL live under the repository tooling directory.

#### Scenario: Run from a clean checkout

- **WHEN** a contributor or CI job invokes the documented Make verification target with the supported toolchain
- **THEN** it uses the locked tooling environment without writing project metadata or a virtual environment at the repository root

#### Scenario: Lock is stale

- **WHEN** tooling metadata changes without its corresponding lock update
- **THEN** verification fails before running the affected check

### Requirement: Migrated tooling preserves verification and initialization behavior

The migration SHALL preserve supported entry points, failure handling, synthetic evidence, and scoped resource ownership. Required validation and dependencies SHALL fail closed. Local stack initialization SHALL preserve dependency readiness, existing-volume behavior, and service isolation.

#### Scenario: Required evidence is missing

- **WHEN** a migrated gate receives invalid configuration or cannot establish required evidence
- **THEN** it exits unsuccessfully with actionable diagnostics and never reports a successful gate

#### Scenario: Verification owns an isolated stack

- **WHEN** full verification completes, fails, or is interrupted
- **THEN** it retains the required evidence and cleans up only resources owned by its invocation under the existing cleanup rules

#### Scenario: Project name is already in use

- **WHEN** a lifecycle-owning verification run requests an existing project name or a name another verification run has claimed
- **THEN** the new invocation fails before touching that project or its volumes

#### Scenario: Initialize and restart local dependencies

- **WHEN** Compose initializes a fresh stack and then restarts it against its existing volumes
- **THEN** the expected databases, topics, buckets, and access controls are present without resetting existing data
