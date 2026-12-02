# audit-service

Append-only audit ingestion, privacy authority, policy-gated subject rights, consent,
retention, holds, expiry-bound export artifacts, breach evidence, and India/EU
transfer records are owned here. The executable v1 contract covers verified
self-service rights, durable request status and artifact download, consent
withdrawal, administrator approval/rejection/export, and institution-scoped
privacy governance operations under `contracts/openapi/v1/openapi.yaml`.

The dependency-free policy core is in
`src/main/java/.../privacy/PrivacyOperations.java`; it enforces policy,
verification, idempotency, holds, erasure, consent, transfer, and artifact
invariants used by the service contract. Run `make self-checks` for the
synthetic rights, hold, erasure, idempotency, and transfer checks.

## Audit and privacy operations

Audit entries are append-only, deduplicated by event identity, and retain only
the identifiers, action, institution scope, reason, outcome, integrity
metadata, and retention class required by `contracts/audit/catalog.yaml`.
Privacy notices, consent, retention holds, and data-request states are
versioned by the schemas under `contracts/privacy/v1`; destructive work fails
closed while a hold is active. Administrator approval, export, and replay
operations require recent MFA, a non-empty `X-Access-Reason`, idempotency, and
audit correlation. The OpenAPI and ownership contracts are the executable
source of truth for request and response shapes.

The durable consumer sink is `AuditIngestionService`. Flyway migration
`V3__audit_ingestion.sql` stores one event identity per institution, hashes
actor and reason values, serializes integrity heads per institution, and
rejects update/delete/truncate attempts. `ingest` returns `DUPLICATE` for an
identical redelivery and rejects a conflicting payload; `search` enforces a
bounded institution-scoped result size. The service method is transport
neutral so the event-consumer adapter can call it in the same transaction.
