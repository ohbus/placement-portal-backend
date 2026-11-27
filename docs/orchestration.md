# Implementation Orchestration

Implementation follows the OpenSpec task order and keeps source changes close to the contracts they satisfy.

## Dependency order

1. Contract gate and repository foundation.
2. Gateway, platform access, identity, topology, and shared reliability primitives.
3. Domain services in parallel: admissions/documents, academics/attendance, finance, assessment/results, and communications/audit/analytics.
4. Provider administration and Angular packaging.
5. End-to-end hardening, telemetry, security, and delivery.

As many domain agents or workstreams as necessary run concurrently to parallelize independent work. Shared contract changes land through the contract gate before consumers change. Service ownership and delegated write scopes are disjoint; the parent orchestrator independently verifies the integrated result; cross-service persistence shortcuts are not accepted.

## Progress rule

The authoritative tracker is [`openspec/changes/bootstrap-india-hei-erp-mvp/tasks.md`](../openspec/changes/bootstrap-india-hei-erp-mvp/tasks.md). A checkbox changes to `[x]` only after the verification text on that same task passes. If implementation reveals a spec or design issue, update the OpenSpec artifacts before continuing.

## Current platform-access verification

Tasks 3.1–3.5 are verified. The current evidence includes the full `make ci`
gate, which covers the Docker-free checks, service tests, and the serialized
PostgreSQL/Kafka integration target, plus the authenticated Compose E2E on the
documented Compose stack. The authenticated E2E was run against verified
commit `16dbfc3` with
`COMPOSE_PROJECT_NAME=placement-portal-e2e make stack-e2e`.
The E2E verifies healthy Compose-managed
applications, JWT rejection, idempotency, transactionally paired audit/outbox
rows, published Kafka delivery, and topology read/write behavior. The
OpenSpec task tracker is authoritative for the individual acceptance evidence.
This evidence does not claim runtime telemetry wiring; telemetry remains a
separate, explicitly tracked concern.
