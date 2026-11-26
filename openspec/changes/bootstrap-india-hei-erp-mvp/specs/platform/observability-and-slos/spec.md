# Spec Delta

## Purpose

Defines measurable operational behavior and privacy-safe telemetry needed to operate, troubleshoot, and verify the ERP locally and in delivery environments.

## ADDED Requirements

### Requirement: Services emit correlated telemetry
Every service SHALL expose Prometheus metrics with bounded `service`, `code`, `errorName`, `category`, and `statusClass` labels matching the `ErrorTelemetry` helper and error-handling documentation. Request, trace, actor, institution, and resource identifiers SHALL remain out of metric dimensions. Services SHALL also emit structured JSON logs and OpenTelemetry traces with service, trace, correlation, institution, and actor identifiers while excluding PII and document contents.

#### Scenario: Trace a user journey
- **WHEN** a request triggers HTTP and Kafka work
- **THEN** W3C trace context links the spans, logs, and metrics across the journey

#### Scenario: Prevent PII leakage
- **WHEN** telemetry records a request, event, or error
- **THEN** sensitive payloads are omitted or redacted and a telemetry test fails if PII appears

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

### Requirement: OTLP endpoint configuration fails closed
Service and observability base configuration SHALL require
`OTEL_EXPORTER_OTLP_ENDPOINT`. A localhost OTLP endpoint MAY appear only in an
explicitly selected local profile; non-local profiles SHALL fail closed when
the endpoint is absent.

#### Scenario: Missing non-local OTLP endpoint
- **WHEN** a non-local service starts without `OTEL_EXPORTER_OTLP_ENDPOINT`
- **THEN** startup fails rather than silently exporting telemetry to localhost
