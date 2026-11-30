# Spec Delta

## Purpose

Defines measurable operational behavior and privacy-safe telemetry needed to operate, troubleshoot, and verify the ERP locally and in delivery environments.

## ADDED Requirements

### Requirement: Services emit correlated telemetry
Every service SHALL expose real Micrometer Prometheus metrics endpoints with
bounded `service`, `code`, `errorName`, `category`, and `statusClass` labels
matching the `ErrorTelemetry` helper and error-handling documentation. Request,
trace, actor, institution, and resource identifiers SHALL remain out of metric
dimensions. Services SHALL emit structured JSON logs with correlation IDs and
OpenTelemetry OTLP traces. W3C trace context SHALL propagate through HTTP and
Kafka.

#### Scenario: Trace a user journey
- **WHEN** a request triggers HTTP and Kafka work
- **THEN** W3C trace context links the spans, logs, and metrics across the journey

### Requirement: Telemetry excludes sensitive data
Logs and traces MAY include the minimum service, trace, correlation,
institution, and actor identifiers needed for governed operations. They SHALL
exclude PII, document contents, secrets, SQL text, and raw exception data.

#### Scenario: Prevent PII leakage
- **WHEN** telemetry records a request, event, or error
- **THEN** sensitive payloads and raw exception data are omitted or redacted
  and a telemetry test fails if PII, document bytes, secrets, or SQL text appear

### Requirement: Runtime telemetry claims require full-mode evidence
Runtime telemetry SHALL NOT be marked complete from static configuration or
unit tests alone. A full verification mode smoke test SHALL prove Prometheus
scraping, searchable Tempo traces, correlated Loki logs, Alloy forwarding,
Grafana datasources and dashboards, Alertmanager rules, PostgreSQL exporter
metrics without query text, privacy redaction, W3C HTTP/Kafka correlation, and
seven-day local retention.

#### Scenario: Prove a correlated smoke request
- **WHEN** the dedicated full-mode telemetry smoke test sends an authenticated
  synthetic request that produces Kafka work
- **THEN** bounded metrics, a searchable end-to-end trace, and structured logs
  are found in the running backends with the same trace and correlation context
  and no prohibited data

#### Scenario: Reject configuration-only telemetry evidence
- **WHEN** collectors, dashboards, or exporters are configured but the full
  runtime smoke test has not passed
- **THEN** telemetry implementation tasks remain incomplete and delivery gates
  do not claim metrics, traces, logs, redaction, correlation, alerts, or
  retention as verified

### Requirement: SLOs are measured and alertable
The system SHALL measure API p95 under 500 ms, 5xx below 1% over 15 minutes, event propagation p95 under 60 seconds, outbox oldest row under 60 seconds, zero sustained DLQ growth, and 99.5% monthly availability.

#### Scenario: Breach an SLO
- **WHEN** a target is exceeded for its configured alert window
- **THEN** the relevant dashboard and alert expose the breach with service and institution-safe context

#### Scenario: Healthy dependency recovery
- **WHEN** a failed dependency recovers
- **THEN** health, error, lag, and retry metrics return to normal only after successful probes and processing

### Requirement: Database behavior is observable without query text
The system SHALL expose PostgreSQL query IDs, counts, duration, I/O, locks, deadlocks, pool use, and table/index metrics through pg_stat_statements and exporters while keeping query text disabled.

#### Scenario: Detect database contention
- **WHEN** lock waits or pool exhaustion increases
- **THEN** metrics and dashboards identify the affected service and database without logging query text or PII

### Requirement: Telemetry delivery is reliable and retained
The system SHALL forward logs and traces through the configured collectors, retain local telemetry for seven days, support production security/audit retention of at least 180 days, and audit export or access to telemetry.

#### Scenario: Collector outage
- **WHEN** the log or trace backend is temporarily unavailable
- **THEN** bounded buffering and health metrics expose the loss risk, application behavior remains safe, and recovery does not silently mislabel missing data

#### Scenario: Verify local retention
- **WHEN** the full verification profile is inspected by its automated smoke
  checks
- **THEN** Prometheus, Tempo, and Loki expose configured seven-day local
  retention and the check fails if any backend uses an unbounded or shorter
  retention setting

### Requirement: OTLP endpoint configuration fails closed
Service and observability base configuration SHALL require
`OTEL_EXPORTER_OTLP_ENDPOINT`. A localhost OTLP endpoint MAY appear only in an
explicitly selected local profile; non-local profiles SHALL fail closed when
the endpoint is absent.

#### Scenario: Missing non-local OTLP endpoint
- **WHEN** a non-local service starts without `OTEL_EXPORTER_OTLP_ENDPOINT`
- **THEN** startup fails rather than silently exporting telemetry to localhost
