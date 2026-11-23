# Development Guide

## Canonical workflow

Use the root Makefile. It keeps Gradle, OpenSpec, and helper scripts behind
stable named targets:

```bash
make help
make doctor
make projects
make build
make check
make ci
make self-checks
```

New Java code must use the `com.subhrodip.placementportal` base package and
the Gradle group `com.subhrodip`; this applies to service code, tests, and
generated application entry points.

The configured Java toolchain is 25. Install or configure a Java 25 toolchain
before compiling service code; the internal wrapper resolves Gradle 9.9.1.

`make check` is the Docker-free repository gate. `make ci` is the complete
CI-equivalent gate and includes the build and self-checks.

## Contracts and requirements

Change public behavior in this order: capability spec, machine-readable contract, implementation, tests, documentation, and task verification. Run:

```bash
make openspec
```

Keep detailed execution state in the OpenSpec task tracker; do not create a second progress ledger.

## Source layout

- `services/` — service implementation.
- `contracts/` — shared contracts only.
- `build-logic/` — Gradle conventions.
- `infra/` — local and delivery support.
- `docs/` — detailed documentation and orchestration.
