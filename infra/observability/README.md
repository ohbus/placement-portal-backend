# Local observability

`application-defaults.yml` is the privacy-safe baseline for Prometheus metrics,
OTLP traces, W3C HTTP/Kafka propagation, and structured JSON logs. The telemetry
Compose profile forwards traces to Tempo and provisions Loki, Grafana,
Alertmanager, and PostgreSQL exporter. Query text and personal payloads are not
part of the telemetry contract. `OTEL_EXPORTER_OTLP_ENDPOINT` is required by
the baseline; localhost is supplied only by an explicit application-local
profile.

`AnalyticsKpiStale` uses `analytics_kpi_queries_total` to alert when an authorized
query reports `STALE` or `NEVER` within a five-minute observation window. It also
handles the first query creating a nonzero counter. Aggregation retains only
the bounded KPI name and warning severity. A fresh query does not cancel other
recent stale queries; the alert clears after the stale observations expire.
This signal is query-driven: it cannot detect an unqueried stale projection.
When monitoring first observes an existing nonzero counter, it conservatively
alerts for up to five minutes even if that query predates monitoring.

`make telemetry` checks the rule contract. Run the synthetic Prometheus rule
fixtures with the same image as Compose:

```sh
docker run --rm --entrypoint /bin/promtool \
  -v "$PWD/infra/observability/prometheus:/rules:ro" -w /rules \
  prom/prometheus:v3.8.0 test rules alerts.test.yml
```

`TELEMETRY_RUNTIME=true make telemetry` additionally verifies that Prometheus
loaded this exact rule and reports healthy rule evaluation. Rule fixtures prove
alert firing and clearing; the runtime gate does not claim delivery to an
external notification receiver.
