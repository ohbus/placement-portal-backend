# Infrastructure

Local dependencies, Keycloak realm import, Kafka topic setup, MinIO buckets, observability configuration, and delivery manifests belong here. Secrets and state remain ignored and local.

Use `make infra-up` for core services, `make infra-up-telemetry` for the
opt-in telemetry profile, `make infra-health` for readiness evidence, and
`make infra-down` to stop the stack without deleting its named volumes.

Every long-running Compose service has a service-native healthcheck, and
dependencies wait for a healthy backing service before starting. Kafka and
MinIO topic/bucket setup remain one-shot initializers whose readiness contract
is successful completion. `make infra-health` verifies both healthy services
and initializer exit code 0.
# Local infrastructure

The Compose foundation is local-only and pinned in `config/local.yaml`. The
MinIO server uses the pinned byte-identical community mirror and the legacy
Bitnami MinIO client because the upstream public images were withdrawn; both
are replaceable through the single image metadata file.

Health checks and named volumes keep the environment reproducible without
committed credentials.
