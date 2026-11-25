# Outbox publication failed

The business transaction remains durable. Inspect the outbox error identity and attempt count, verify broker health, and allow bounded retry with jitter. Do not manually duplicate the business command. If correlation metadata is missing, verify the durable `MISSING_CORRELATION_ID` quarantine marker before reviewing the DLQ payload. After recovery, confirm one event per outbox record and no sustained DLQ growth.
