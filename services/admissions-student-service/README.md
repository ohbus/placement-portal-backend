# admissions-student-service

Applications, admissions, enrolment, student registry, and student lifecycle.

The executable v1 contract covers admission cycles, application submission and
transitions (including the explicit `VERIFY` decision), and exactly-once enrolment at `/api/v1/admissions/cycles`,
`/api/v1/applications`, `/api/v1/applications/{applicationId}/transitions`,
and `/api/v1/enrolments`. Commands are institution-scoped, idempotent, audited,
and use typed schemas from `contracts/openapi/v1/openapi.yaml` and
`contracts/json-schema/v1`.
