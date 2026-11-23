# Contracts

Contracts are versioned independently from service implementations and are the only shared boundary between services.

- `openapi/v1/` — public REST contracts.
- `asyncapi/v1/` — Kafka channels and message bindings.
- `json-schema/v1/` — payload schemas.
- `cloudevents/v1/` — common event envelope rules.
- `authorization/` — capability and scope matrix.
- `kpi/` — non-PII KPI catalog.
- `slo/` — service objectives and alert thresholds.
