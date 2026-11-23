# Architecture

The backend is a Gradle monorepo of coarse-grained Micronaut services. Each service owns its database, migrations, repositories, authorization decisions, tests, and operational documentation. Services communicate through versioned REST or Kafka contracts; they never query another service's database.

The canonical Gradle group is `com.subhrodip`; Java implementation and test
packages use `com.subhrodip.placementportal.<service>`. Do not introduce the
any pre-canonical namespace.

## Service boundaries

See [`services/README.md`](../services/README.md) and each service README for the local steering rule. The deployables are gateway, platform/access, admissions/student, academics/attendance, finance, assessment/results, communications, documents, audit, analytics, and provider administration.

## Shared boundaries

`contracts/` contains the only shared API and event boundary. OpenAPI covers synchronous `/api/v1` calls. AsyncAPI, CloudEvents, and JSON Schema cover Kafka propagation. Authorization, KPI, and SLO catalogs are versioned alongside these contracts.

Every tenant-owned record carries `institution_id`. Identity is the Keycloak issuer-plus-subject pair. Global provider access requires MFA, reason capture, and audit. Events exclude PII and document bytes.
