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

`POST /api/v1/analytics/rebuild` is an authenticated, scope-checked replacement
of one institution projection from canonical event history. `POST
/api/v1/analytics/replay` is provider-only and requires recent MFA plus a
non-empty `X-Access-Reason`. All payloads are identifier-only and must not
contain names, contact details, document bytes, tokens, secrets, or SQL.

Each KPI query increments the non-PII `analytics_kpi_queries_total` metric with
the KPI identifier and `FRESH`, `STALE`, or `NEVER` freshness state.

The versioned contracts and KPI catalog are under
`contracts/asyncapi` and `contracts/kpi/catalog.yaml`; the local migration is
`src/main/resources/db/migration/V1__analytics.sql`.

Kafka-fed non-PII KPI projections and provider/institution analytics APIs.
