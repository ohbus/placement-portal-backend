# Implementation Orchestration

Implementation follows the OpenSpec task order and keeps source changes close to the contracts they satisfy.

## Dependency order

1. Contract gate and repository foundation.
2. Gateway, platform access, identity, topology, and shared reliability primitives.
3. Domain services in parallel: admissions/documents, academics/attendance, finance, assessment/results, and communications/audit/analytics.
4. Provider administration and Angular packaging.
5. End-to-end hardening, telemetry, security, and delivery.

At most six domain agents or workstreams run concurrently. Shared contract changes land through the contract gate before consumers change. Service ownership is disjoint; cross-service persistence shortcuts are not accepted.

## Progress rule

The authoritative tracker is [`openspec/changes/bootstrap-india-hei-erp-mvp/tasks.md`](../openspec/changes/bootstrap-india-hei-erp-mvp/tasks.md). A checkbox changes to `[x]` only after the verification text on that same task passes. If implementation reveals a spec or design issue, update the OpenSpec artifacts before continuing.
