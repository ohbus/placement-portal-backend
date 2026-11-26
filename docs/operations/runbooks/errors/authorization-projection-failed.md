# Authorization projection failed

Keep the authoritative membership or role change durable and fail closed for
the affected scope. Inspect the catalog error identity, consumer/topic, retry
attempts, `next_retry_at`, and safe envelope metadata. Do not acknowledge a
failed projection merely because retry metadata was written: the scheduled
retry worker must claim only due rows in bounded, non-blocking batches and
must leave the row retry-pending or dead-lettered when the transaction cannot
commit.

For malformed or schema-invalid authorization events, quarantine the exact raw
payload as text and record its SHA-256 digest, stable error identity, topic and
consumer, attempts, and available correlation/trace metadata before allowing
the offset to be acknowledged. This includes payloads with no usable event
UUID; never coerce invalid JSON into a JSON column or discard it while looking
for an ID. Raw malformed authorization quarantine records are never parsed or
replayed. After producer or schema correction, the producer must emit a new,
complete valid versioned event through normal Kafka ingress; do not edit or
reuse the raw quarantine payload as replay input.

After dependency or producer/schema recovery, use only the internal
authenticated operator replay capability for a valid terminal inbox projection
record whose retained payload has passed full envelope and schema validation.
It must compare-and-set that eligible terminal record so concurrent replay
requests have one winner, and must commit the replay state transition,
projection effect, and audit metadata atomically. An associated authorization
quarantine status may become `REPLAYED` only as bookkeeping for that valid
projection replay; it never authorizes parsing or replaying `raw_payload`.
Verify the audit record contains issuer and subject, explicit scope, reason,
outcome, event identity, correlation ID, and W3C trace context when available,
without raw payload or PII. Verify duplicate delivery produces no second
authorization effect. The public replay HTTP route is future-only and must not
be added or invoked from this runbook.
