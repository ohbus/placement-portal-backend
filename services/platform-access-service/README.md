# platform-access-service

Institution topology, tenant lifecycle, identity mapping, memberships, roles, permissions, and authorization projections.

`POST /api/v1/topology/institutions` requires a valid `Idempotency-Key`, a
provider super-admin token with `MFA_RECENT`, and a non-empty reason. Reusing a
key with a different command is a conflict. Topology mutations write the
institution, audit row, idempotency record, and topology outbox event in one
transaction. Authorization projections consume the dedicated identity topics
with inbox deduplication.

JWT issuer, API audience, and Keycloak JWKS URL are required environment
variables with no application defaults. The local profile supplies synthetic
values explicitly. Local `mfa_assurance=MFA_RECENT` is emitted by a
password-backed fixture with `mfa_assurance_source=synthetic-test-only` and is
test-only. Deployments must provide `MFA_ASSURANCE_SOURCE=authenticator-backed`
and an issuer configuration that emits that source only after authenticator-backed
MFA.
