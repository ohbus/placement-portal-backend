# Spec Delta

## Purpose

Defines event-fed, non-PII operational analytics for institution and provider decisions without making the analytics service authoritative for academic transactions.

## ADDED Requirements

### Requirement: KPI projections cover the MVP lifecycle
The system SHALL project application conversion, enrolment totals, registration completion, attendance shortage, fees demanded/collected/outstanding, marks completion, and results published from versioned events.

#### Scenario: Update a KPI
- **WHEN** an accepted enrolment or collected payment event is consumed
- **THEN** the applicable institution KPI projection updates with event time and freshness metadata

#### Scenario: Ignore invalid event
- **WHEN** a malformed or unknown-scope event arrives
- **THEN** the projection rejects it, records a metric and auditable failure, and does not alter KPI values

### Requirement: Analytics queries enforce scope
The system SHALL return KPI views only for the caller's institution or approved provider scope and SHALL avoid returning PII or document contents.

#### Scenario: Institution KPI query
- **WHEN** an institution operator queries a supported time range
- **THEN** only that institution's aggregate values and freshness state are returned

#### Scenario: Provider global query
- **WHEN** a super-admin with MFA requests a cross-institution KPI export with a reason
- **THEN** the aggregate export is permitted and audited; without the reason it is denied

### Requirement: Projections are idempotent and recoverable
The system SHALL deduplicate events, track projection offsets and freshness,
retry transient failures with bounded policy, quarantine poisoned events in a
DLQ, and support authorized replay and controlled rebuilds without duplicating
aggregate values.

#### Scenario: Duplicate event
- **WHEN** the same payment event is delivered twice
- **THEN** the collected total changes once and the duplicate is acknowledged

#### Scenario: Rebuild after outage
- **WHEN** a projection is rebuilt after consumer failure
- **THEN** it converges to the event history, exposes lag during rebuild, and preserves query scope

#### Scenario: Replay a poisoned event
- **WHEN** an authorized operator replays a corrected quarantined event with MFA and a reason
- **THEN** the projection applies the business effect at most once and records replay, correlation, scope, and outcome in append-only audit history

### Requirement: Analytics is observable and compatible
The system SHALL expose projection lag, freshness, query latency, and failure
metrics with W3C traces, structured logs without PII, audit exports, dashboard
views and links, freshness alerts, and schema compatibility results.

#### Scenario: Stale KPI
- **WHEN** an upstream outage makes a KPI older than its freshness target
- **THEN** the response marks it stale, monitoring receives an alert signal, and no stale value is presented as current

#### Scenario: Observed stale KPI alert
- **WHEN** an authorized KPI query reports `STALE` or `NEVER`
- **THEN** Prometheus raises `AnalyticsKpiStale` for observed non-current queries in a five-minute window, including a newly created nonzero query counter
- **AND** the alert retains only the bounded KPI identifier and severity, without institution, actor, resource, or correlation identifiers
- **AND** fresh-only queries and expired stale-query observations do not keep the alert firing; this query-driven signal does not monitor unqueried projections

#### Scenario: Authenticated explicit lifecycle event ingress
- **WHEN** a caller with a verified JWT issuer, audience, recent MFA assurance, and institution scope posts a supported lifecycle projection event to `/api/v1/analytics/events`
- **THEN** the durable institution projection applies the event once, including across service restart, and exposes current or stale freshness through the scoped KPI query endpoint
- **AND** unauthenticated, untrusted-assurance, and cross-institution requests cannot change or read the projection
- **AND** query counters expose only bounded KPI and freshness dimensions

#### Scenario: Kafka lifecycle event ingress
- **WHEN** a versioned CloudEvent arrives on a supported lifecycle topic
- **THEN** the analytics consumer validates the envelope, projects the non-PII data once, and acknowledges duplicate deliveries without changing the aggregate
- **AND** malformed envelopes fail closed without a KPI mutation
