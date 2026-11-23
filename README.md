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
make infra-up
make infra-up-telemetry
make check
make self-checks
make infra-health
make infra-down
```

`make check` validates the repository without requiring Docker. `make ci` is
the authoritative CI-equivalent gate and adds the build and executable
self-checks. `make infra-up*` changes local Docker containers and named
volumes; `make infra-down` removes containers but preserves named volumes.
`make self-checks` produces executable privacy and reliability evidence.

Service/domain workflows, gateway behavior, and the Angular UI remain deferred
until their OpenSpec requirements are implemented.
