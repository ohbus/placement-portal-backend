# Privacy operations

The audit service is the privacy authority for the India-hosted ERP. Its current
privacy policy core is dependency-free and self-check-only; no public HTTP privacy
request, governance, or export endpoint is executable in this slice. The versioned
privacy schemas and ownership declarations are future/contract-only until a durable
runtime exists. Data-owning
services remain responsible for their records, but every personal-data command,
event, document, export, and retention worker must carry the privacy envelope and
implement the hook registered in [`contracts/privacy/hooks.yaml`](../contracts/privacy/hooks.yaml).

This runtime boundary is intentional: the audit-and-compliance capability spec
describes the target durable privacy runtime, while the executable slice currently
provides the platform audit search and the synthetic policy self-check only. No
client should infer that a privacy HTTP operation exists from a versioned schema.

## Request flow

The following is the target flow for the future durable privacy runtime; it is not
an available HTTP workflow today.

1. A subject submits an access, rectification, erasure, restriction, portability,
   objection, or consent-withdrawal request with subject or documented administrator
   verification.
2. The request is institution-scoped, deduplicated by idempotency key, and stays
   `PENDING_APPROVAL`.
3. A platform super-admin supplies recent MFA and a reason. Approval is append-only
   and correlated; no institution operator can approve a global privacy operation.
4. Owning services perform the approved hook. The versioned export-artifact schema
   is future-facing; this executable slice does not create or serve public privacy
   artifacts. Rectification records field names and hashes, never old/new
   values in telemetry.
5. Erasure deletes eligible fields, anonymizes retained academic/financial/statutory
   data, leaves minimal tombstones, and skips destructive work while a hold is active.

Missing policy, missing institution scope, failed verification, expired download
capability, and missing transfer approval fail closed. Optional communications and
analytics stop at restriction, objection, or consent withdrawal; mandatory academic,
financial, security, and audit processing continues.

## India/EU installations

India is the default installation. EU is separately deployed with replication disabled.
An explicit approved transfer record is required for any cross-installation read,
callback, or replication and must include purpose, legal basis, safeguards, scope,
and expiry. Breach notification is manual evidence preparation in the MVP; the
system does not call an unconfigured regulator endpoint.

Run the local verification through the canonical workflow with:

```text
make contracts
make privacy
make self-checks
```
