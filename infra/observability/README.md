# Local observability

`application-defaults.yml` is the privacy-safe baseline for Prometheus metrics,
OTLP traces, W3C HTTP/Kafka propagation, and structured JSON logs. The telemetry
Compose profile forwards traces to Tempo and provisions Loki, Grafana,
Alertmanager, and PostgreSQL exporter. Query text and personal payloads are not
part of the telemetry contract. `OTEL_EXPORTER_OTLP_ENDPOINT` is required by
the baseline; localhost is supplied only by an explicit application-local
profile.
