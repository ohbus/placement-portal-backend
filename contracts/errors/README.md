# Governed error contract

`error-catalog.yaml` is the authoritative registry for stable error identities. Request handling uses the checked-in Java catalog in `libs/errors`; it does not parse YAML at runtime.

`problem.schema.json` defines the RFC 9457 `application/problem+json` representation. `requestId` is the canonical request identity. During v1, `correlationId` is retained as a compatibility alias and must contain the same UUID.

Public problems contain safe catalog text only. Stack traces, exception classes, causes, SQL, credentials, tokens, raw payloads, and unrestricted exception messages are internal-only.
