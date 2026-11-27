# Platform access slice

The gateway exposes the contract-defined `/api/v1/topology` routes and forwards
authenticated requests to `platform-access-service`. Institution operators are
limited to their memberships. Provider super-admin reads and mutations require
recent MFA assurance; cross-institution operations also require a non-blank
`X-Access-Reason`.

Topology commands require `Idempotency-Key`. An equivalent retry returns the
original result; a different command using the same key returns the cataloged
idempotency conflict problem. Successful mutations commit the business row,
audit record, and outbox event together. Outbox failures retain safe error
identity, correlation and trace context, bounded attempts, and retry or
dead-letter status without putting processing errors in the business event.

All failures use the shared catalog and RFC 9457 problem shape. Cross-tenant
reads use the hidden-resource identity so callers cannot infer whether another
institution exists. See [`error-handling.md`](error-handling.md) and the
operational [error runbooks](operations/runbooks/errors/).

Run the executable checks with:

```bash
make check
make integration-test
make ci
```

`make check` is the Docker-free local gate and does not claim the database
reliability proof. `make integration-test` requires Docker, starts isolated
PostgreSQL and Kafka Testcontainers, and is the reliability proof included by
`make ci`; use synthetic data only. The verified authenticated Compose E2E is
run separately with `COMPOSE_PROJECT_NAME=placement-portal-e2e make stack-e2e`.
The latest verified run was against commit `16dbfc3`. This E2E evidence covers
the application journey only and does not claim runtime telemetry wiring.
