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
