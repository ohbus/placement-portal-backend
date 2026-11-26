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

The current evidence pass leaves tasks 3.1–3.5 open. `make check` is the
Docker-free local gate, while the serialized Docker-backed integration target
(`make integration-test`) is the PostgreSQL/Kafka reliability proof included
by `make ci`. Authenticated Compose E2E remains unverified because the
Compose-managed gateway and platform-access services are not healthy; earlier
manually mounted application containers are not evidence for the Compose-
managed E2E requirement. Those tasks must remain unchecked until the stated
acceptance scenarios pass on the documented Compose stack.
