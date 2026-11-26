# Corrupt event

Quarantine the event without applying business state. Inspect only safe envelope metadata and the catalog error identity. Raw malformed authorization quarantine records are never parsed or replayed. After the producer or schema is corrected, the producer must emit a new, complete valid versioned event through normal Kafka ingress.

The internal authenticated replay capability in this slice applies only to a valid terminal inbox projection record whose retained payload has already passed full envelope and schema validation. An associated quarantine status may become `REPLAYED` only as part of that valid projection replay; that status never makes the raw quarantine payload replayable. Replay retains compare-and-set ownership, MFA, reason, and atomic projection/audit requirements. There is no public replay HTTP route in this slice.
