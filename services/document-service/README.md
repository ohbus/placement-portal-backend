# document-service

The service owns institution-scoped document metadata and private MinIO objects. Uploads require a
checksum and an idempotency key, remain unavailable until ClamAV reports `CLEAN`, and are quarantined
or left pending when scanning fails. Download responses are five-minute S3 capabilities issued only
after the authenticated principal's `institution_id` matches the document institution.

Local configuration uses `DOCUMENT_STORAGE_ENDPOINT`, `DOCUMENT_STORAGE_BUCKET`,
`DOCUMENT_STORAGE_ACCESS_KEY`, `DOCUMENT_STORAGE_SECRET_KEY`, `CLAMAV_HOST`, and `CLAMAV_PORT`.
The JSON upload route is `POST /api/v1/documents` with a base64-encoded `content` field; generated
document coordination uses the same durable metadata and idempotency boundary.

Uploads are accepted only for `application/pdf`, `image/jpeg`, and
`image/png`, up to 10 MiB. The caller supplies the SHA-256 checksum and an
idempotency key. Metadata is first recorded as `PENDING_SCAN`; only a clean
ClamAV result changes it to `AVAILABLE`. An infected result is
`QUARANTINED`, deletes the private object, and never produces a download
capability. An unavailable scanner leaves the document pending.

`GET /api/v1/documents/{documentId}/download` requires the caller's current
`institution_id` claim and `X-Institution-Id` header to match. The returned
capability expires after five minutes. Repeating an upload with the same key
and intent returns the original document; changing the intent with that key
returns a conflict. Document content is never placed in Kafka events or
structured logs.

The documented lifecycle and admissions REST examples are kept executable in
`contracts/fixtures/admissions-document-examples.json` and validated by
`make contracts`, keeping `PENDING_SCAN → AVAILABLE` and
`PENDING_SCAN → QUARANTINED` behavior aligned with checked-in contracts.
