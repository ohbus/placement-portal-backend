# admissions-student-service

Applications, admissions, enrolment, student registry, and student lifecycle.

The executable v1 contract covers admission cycles, application submission and
transitions (including the explicit `VERIFY` decision), and exactly-once enrolment at `/api/v1/admissions/cycles`,
`/api/v1/applications`, `/api/v1/applications/{applicationId}/transitions`,
and `/api/v1/enrolments`. Commands are institution-scoped, idempotent, audited,
and use typed schemas from `contracts/openapi/v1/openapi.yaml` and
`contracts/json-schema/v1`.

## Local command flow

1. Create an open cycle with `POST /api/v1/admissions/cycles`.
2. Submit an application with `POST /api/v1/applications`, supplying an
   `Idempotency-Key`, `X-Correlation-Id`, and (for an operator) an
   `X-Access-Reason`.
3. Move the application through `START_REVIEW`, `VERIFY`, `OFFER`, and
   `ACCEPT` (or `REJECT`/`WITHDRAW`) with
   `POST /api/v1/applications/{applicationId}/transitions`.
4. Enrol an accepted application once with `POST /api/v1/enrolments`.

`VERIFY` requires a reason and an empty requested-items list. `OFFER` is
rejected until verification has been recorded. Reusing an idempotency key
with the same institution and command returns the original result; reusing
it with a different command is a conflict. Enrolment creates one student,
one application-to-student link, one enrolment outcome, and one
`student.enrolled` outbox event.

Application events contain identifiers and institution scope only. Applicant
names, contact details, and document bytes remain outside event payloads.

The executable REST examples and lifecycle fixture are checked by `make contracts`
in `contracts/fixtures/admissions-document-examples.json`; the corresponding
event examples are validated against the versioned schemas in
`contracts/fixtures/admissions-events.json`. Idempotency uses the command's
`Idempotency-Key` together with institution scope and command intent.
