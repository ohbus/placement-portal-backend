# Operations Guide

Local infrastructure belongs under `infra/` and is documented by its directory README. The target local stack includes PostgreSQL, Apache Kafka 4.4 in KRaft mode, Keycloak, MinIO, Mailpit, ClamAV, Prometheus, Grafana, Tempo, Loki, Alloy, Alertmanager, and PostgreSQL exporter.

Services must expose health, Prometheus metrics, structured JSON logs, and OpenTelemetry traces with W3C propagation. Telemetry excludes PII, document contents, and query text. Failure handling uses durable outbox/inbox records, bounded retries, DLQs, and audited replay.

Use synthetic data only. Do not commit local credentials or dependency state.

Use the Makefile for local operations:

```text
make infra-up
make infra-up-telemetry
make infra-health
make infra-logs
make infra-down
make stack-up
make stack-health
make stack-logs
make stack-down
```

The core target changes local Docker state. The telemetry profile is opt-in;
all long-running services are healthchecked, dependencies are health-gated, and
`make infra-health` checks healthy core/telemetry containers plus successful
completion of the Kafka and MinIO initializers.
`make infra-down` does not remove named volumes.

The application profile builds and runs `gateway-service` on port 8080 and
`platform-access-service` on port 8081. The imported local Keycloak realm
contains the synthetic `provider-admin` user with the example-only password;
replace it before any shared environment use. Fresh PostgreSQL volumes create
the separate `platform_access` database and apply its Flyway migrations.
