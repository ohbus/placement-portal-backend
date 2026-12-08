# Architecture

The backend is a Gradle monorepo of coarse-grained Micronaut services. Each service owns its database, migrations, repositories, authorization decisions, tests, and operational documentation. Services communicate through versioned REST or Kafka contracts; they never query another service's database.

The canonical Gradle group is `com.subhrodip`; Kotlin implementation and test
packages use `com.subhrodip.placementportal.<service>`. Do not introduce any
pre-canonical namespace. The Kotlin/Micronaut migration is complete: all
in-scope services, libraries, tests, and the migration runner are Kotlin
targeting JVM 25, with zero Java sources permitted in scope under
`make kotlin-migration-strict`.

## Service boundaries

See [`services/README.md`](../services/README.md) and each service README for the local steering rule. The deployables are gateway, platform/access, admissions/student, academics/attendance, finance, assessment/results, communications, documents, audit, analytics, and provider administration.

## Shared boundaries

`contracts/` contains the only shared API and event boundary. OpenAPI covers synchronous `/api/v1` calls. AsyncAPI, CloudEvents, and JSON Schema cover Kafka propagation. Authorization, KPI, and SLO catalogs are versioned alongside these contracts.

Every tenant-owned record carries `institution_id`. Identity is the Keycloak issuer-plus-subject pair. Global provider access requires MFA, reason capture, and audit. Events exclude PII and document bytes.
