# Privacy Operations Contract Guide

`v1/` contains the machine-readable GDPR/DPDP boundary. Every personal-data command,
event, document, export, and worker input carries `privacy-envelope.schema.json`.
These schemas back the durable privacy HTTP runtime, which owns request,
governance, artifact, and recovery workflows. The executable OpenAPI advertises
the authenticated privacy routes and the local Compose E2E exercises verification,
requests, approval, export, and private artifact download.

The India installation is the default. The EU installation is separate; the only
allowed cross-installation path is an approved, expiring transfer record. The
catalog is technical configuration, not legal advice: legal review must set the
actual retention periods, notices, lawful bases, safeguards, and breach decisions.

Synthetic data is mandatory for tests and local development. The following are
never allowed in logs, metrics, traces, Kafka payloads, audit reasons, or document
metadata: email, phone, Aadhaar, APAAR, roll number, document content, raw field
values, access tokens, secrets, or database query text.

The privacy authority uses these states:

- requests: `PENDING_APPROVAL`, `APPROVED`, `REJECTED`, `IN_PROGRESS`, `COMPLETED`, `BLOCKED`, `FAILED`;
- consent: `GRANTED`, `WITHDRAWN`, `EXPIRED`;
- transfers: `PROPOSED`, `APPROVED`, `EXPIRED`, `REVOKED`.

Exports are private JSON/CSV artifacts with a short expiry and one audited
download. Regulator communication is manual evidence preparation in this MVP.
