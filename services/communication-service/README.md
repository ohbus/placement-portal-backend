# Communication service

This service owns institution-scoped notice templates, resolved recipient
identifiers, Mailpit email delivery, deterministic local SMS delivery, bounded
retry, and delivery audit metadata. It never publishes message bodies or
contact destinations in events, logs, metrics, or traces.

## Notice command

`POST /api/v1/notices` requires an authenticated operator whose
`institution_id` claim matches the command, recent MFA (`MFA_RECENT`), a
non-empty `X-Access-Reason`, `Idempotency-Key`, and `X-Correlation-Id`.
Provider access accepts the deployed Keycloak `platform-super-admin` role (or
its normalized `ROLE_PLATFORM_SUPER_ADMIN` form) while retaining all of those
institution, MFA, reason, and idempotency checks.

The command carries a versioned `templateName`, `templateVersion`, audience,
subject/body, and synthetic recipient identifiers. A duplicate idempotency key
returns the original result; a changed command is rejected. Delivery retries
three times. Persistent adapter failures enter `DLQ` and can only be retried by
the reasoned, MFA-protected `POST /api/v1/notices/{noticeId}/replay` operation.

Email is sent to the local Mailpit API (`MAILPIT_ENDPOINT`); SMS is deterministic
and local. A destination beginning with `+000` intentionally exercises the
local SMS failure path. The SQL migration protects `notice_audit` with an
append-only trigger.

Authorized operators can search bounded delivery history with
`GET /api/v1/notices/audit?limit=50&offset=0`, supplying institution, reason,
recent-MFA, correlation, and optional W3C trace headers. The response exposes
only event/notice identifiers, action/outcome, correlation/trace context,
timestamps, and integrity hashes; actor, reason, destinations, and message
content are never exported. Searches append an auditable event and increment
the bounded `audit_search` delivery metric.

The authoritative event and authorization schemas are under
`contracts/asyncapi`, `contracts/json-schema`, and
`contracts/authorization`; this service stores only service-owned records.

## Operator recovery and contracts

`POST /api/v1/notices/{noticeId}/replay` is the only delivery recovery path.
It requires the provider role, recent MFA, a non-empty `X-Access-Reason`,
`Idempotency-Key`, and `X-Correlation-Id`; every attempt is recorded in the
append-only audit trail. The delivery state machine is `PENDING` → `SENT`,
`RETRYING`, or `DLQ`, and duplicate commands or replay keys do not create a
second delivery. The versioned command/event ownership and authorization
contracts are the source of truth for clients.

Anonymous Prometheus scraping is available at `/api/v1/metrics` (and
`/prometheus`). The `placementportal_notice_delivery_total` counter is tagged
only by service and outcome (`published`, `sent`, `retry`, `failed`, `dlq`, or
`audit_search`); it never
contains recipient, message, or exception data.
