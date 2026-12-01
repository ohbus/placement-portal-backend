# document-service

The service owns institution-scoped document metadata and private MinIO objects. Uploads require a
checksum and an idempotency key, remain unavailable until ClamAV reports `CLEAN`, and are quarantined
or left pending when scanning fails. Download responses are five-minute S3 capabilities issued only
after the authenticated principal's `institution_id` matches the document institution.

Local configuration uses `DOCUMENT_STORAGE_ENDPOINT`, `DOCUMENT_STORAGE_BUCKET`,
`DOCUMENT_STORAGE_ACCESS_KEY`, `DOCUMENT_STORAGE_SECRET_KEY`, `CLAMAV_HOST`, and `CLAMAV_PORT`.
The JSON upload route is `POST /api/v1/documents` with a base64-encoded `content` field; generated
document coordination uses the same durable metadata and idempotency boundary.
