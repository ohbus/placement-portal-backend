# platform-access-service

Institution topology, tenant lifecycle, identity mapping, memberships, roles, permissions, and authorization projections.

`POST /api/v1/topology/institutions` requires a valid `Idempotency-Key`, a
provider super-admin token with `MFA_RECENT`, and a non-empty reason. Reusing a
key with a different command is a conflict. Topology mutations write the
institution, audit row, idempotency record, and topology outbox event in one
transaction. Authorization projections consume the dedicated identity topics
with inbox deduplication.
