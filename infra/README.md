# Infrastructure

Local dependencies, Keycloak realm import, Kafka topic setup, MinIO buckets, observability configuration, and delivery manifests belong here. Secrets and state remain ignored and local.

Use `make core-up` for every application service plus core dependencies, or
`make full-up` for the same isolated project with telemetry. `make
full-verification` rebuilds images, waits for one-shot migrations and health
gates, runs authenticated E2E and telemetry checks, and removes only its own
containers, networks, and volumes. `make infra-health` remains useful for
dependency-only checks; `make infra-down` preserves named volumes.

Every long-running Compose service has a service-native healthcheck, and
dependencies wait for a healthy backing service before starting. Database
migrations run in dedicated one-shot containers using migration-owner roles;
application containers use restricted runtime roles with Flyway disabled.
Kafka and MinIO topic/bucket setup remain one-shot initializers whose
readiness contract is successful completion.

`make package-smoke` emits SHA-256 and CycloneDX evidence under the ignored
`build/package-evidence/` directory. Credentials in Compose are synthetic
example defaults only; provide local environment overrides for development and
never commit them.
# Local infrastructure

The Compose foundation is local-only and pinned in `config/local.yaml`. The
MinIO server uses the pinned byte-identical community mirror and the legacy
Bitnami MinIO client because the upstream public images were withdrawn; both
are replaceable through the single image metadata file.

Health checks and named volumes keep the environment reproducible without
committed credentials. PostgreSQL data is stored in the versioned
`${COMPOSE_PROJECT_NAME:-placement-portal-local}_postgres-data-v19` volume.
`make infra-down` preserves it, while the previous unversioned
`${COMPOSE_PROJECT_NAME:-placement-portal-local}_postgres-data` volume is left
untouched when upgrading from PostgreSQL 18. Do not point PostgreSQL 19 at that
old data directory; use a PostgreSQL-supported `pg_dump`/`pg_restore` or
`pg_upgrade` migration with a backup, then remove the old volume only after the
new data has been verified.
