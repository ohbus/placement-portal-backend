# Analytics service

The service owns non-PII, event-fed operational KPI projections. It never becomes
authoritative for admissions, academic, attendance, finance, or assessment data.

Supported projections are `application-conversion`, `enrolment-total`,
`registration-completion`, `attendance-shortage`,
`fees-demanded-collected-outstanding`, `marks-completion`, `results-published`,
`notices-delivered`, and `privacy-requests-completed`.

`POST /api/v1/analytics/events` is an authenticated institution-scoped consumer
endpoint. Duplicate event IDs are acknowledged without changing the aggregate.
Malformed, unsupported, or privacy-unsafe payloads are quarantined. KPI reads
return `FRESH`, `STALE` (older than five minutes), or `NEVER` freshness metadata.

The service also consumes versioned CloudEvents from the lifecycle Kafka topics
(`student.application.v1`, `student.enrolled.v1`, `academics.registration.v1`,
`attendance.marked.v1`, `finance.payment.v1`, `assessment.result.published.v1`,
and `communication.notice.delivered.v1`) with the `analytics-projection` group.
The same validation and event-id deduplication rules apply to broker delivery.

`POST /api/v1/analytics/rebuild` is an authenticated, scope-checked replacement
of one institution projection from canonical event history. `POST
/api/v1/analytics/replay` is provider-only and requires recent MFA plus a
non-empty `X-Access-Reason`. All payloads are identifier-only and must not
contain names, contact details, document bytes, tokens, secrets, or SQL.

Each KPI query increments the non-PII `analytics_kpi_queries_total` metric with
the KPI identifier and `FRESH`, `STALE`, or `NEVER` freshness state.

## KPI operations and contracts

The catalog in `contracts/kpi/catalog.yaml` defines every projection, source,
freshness threshold, and controlled rebuild policy. Operators use the
reasoned, MFA-protected replay endpoint for poisoned-event recovery; rebuilds
are institution-scoped and audited. A projection is `FRESH` for five minutes,
then `STALE` until a successful rebuild or new event arrives, and remains
`NEVER` until its first accepted event. These states are exposed without
identifiers beyond the KPI name and institution-scoped aggregate.

The versioned contracts and KPI catalog are under
`contracts/asyncapi` and `contracts/kpi/catalog.yaml`; the local migration is
`src/main/resources/db/migration/V1__analytics.sql`.

Kafka-fed non-PII KPI projections and provider/institution analytics APIs.
