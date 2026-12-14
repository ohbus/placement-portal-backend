# Placement Portal Backend

Backend implementation and contracts for the India higher-education ERP MVP.

- Start with [`docs/README.md`](docs/README.md) for architecture, development, operations, and orchestration.
- Read [`CONTRIBUTING.md`](CONTRIBUTING.md) before changing code.
- Track implementation in [`openspec/changes/bootstrap-india-hei-erp-mvp/tasks.md`](openspec/changes/bootstrap-india-hei-erp-mvp/tasks.md).

## Canonical workflow

The root Makefile is the public contributor, hook, CI, and local-operations
interface. Run `make help` for the complete target list.

```text
make help
make doctor
make core-up
make core-verification
make full-verification
make package-smoke
make check
make self-checks
make infra-health
make infra-down
```

`make check` is the Docker-free local repository gate. `make ci` is the
authoritative CI-equivalent gate: it adds the build, executable self-checks,
and the PostgreSQL/Kafka Testcontainers reliability proof. `make ci` therefore
requires a working Docker daemon. `make core-up` and `make full-up` change only
the configured Compose project. `make core-verification` and
`make full-verification` own isolated rebuilds, one-shot migration checks,
health-gated E2E, and volume-scoped teardown; the latter also runs telemetry
smoke. `make infra-down` removes
containers but preserves versioned named volumes. PostgreSQL major-version
upgrades use a new volume; follow `infra/README.md` for the explicit
dump/restore or `pg_upgrade` path before removing the old volume. `make package-smoke` emits local
checksum and CycloneDX evidence.

The OpenSpec change remains the source of truth for domain and UI acceptance;
the Compose core/full modes cover every implemented application service.

The Kotlin/Micronaut migration is complete (tracked in
[`openspec/changes/migrate-java-to-kotlin-micronaut/`](openspec/changes/migrate-java-to-kotlin-micronaut/)).
All in-scope services, libraries, tests, and the migration runner are Kotlin
targeting JVM 25 under `com.subhrodip.placementportal.<service>`, with zero Java
sources permitted in scope under `make kotlin-migration-strict`.
