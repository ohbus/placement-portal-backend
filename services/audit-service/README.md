# audit-service

Append-only audit ingestion, privacy authority, policy-gated subject rights, consent,
retention, holds, future-facing export artifacts, breach evidence, and India/EU
transfer records are defined here; the current executable service exposes no public
privacy HTTP routes.

The dependency-free policy core is in
`src/main/java/.../privacy/PrivacyOperations.java`; it is self-check-only and does
not expose public HTTP privacy request, governance, or export routes.
Its rights, retention, consent, hold, transfer, and artifact behavior is therefore
verification coverage for the future durable runtime, not a deployed HTTP promise.
Run `make self-checks` for the synthetic rights,
hold, erasure, idempotency, and transfer checks.
