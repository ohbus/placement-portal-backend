# academics-attendance-service

Programmes, curricula, courses, offerings, registration, teaching sessions, and attendance.
# Academics and attendance service

This service owns institution-scoped academic structure and attendance state. It
uses PostgreSQL migrations under `src/main/resources/db/migration` and exposes
versioned commands below. Every mutation requires an authenticated principal,
fresh authorization projection, an institution claim matching the command, and
an `Idempotency-Key`.

## Academic setup

Create an active year, term, programme, curriculum version, course, and offering
in that order. Pass the active curriculum version as `curriculumId` when creating
an offering; inactive or cross-institution curriculum references are rejected.
An offering may include the assigned faculty subject and creates
the corresponding faculty assignment. Inactive curriculum versions cannot be
used for new setup. References are always checked against the command's
institution before writes.

## Registration and attendance

Registration locks the offering row before checking state, capacity, and the
institution-scoped duplicate constraint. Sessions and marks are owned by the
offering's assigned faculty. A session with `locked_at` set cannot be edited;
attendance corrections require an academic operator/admin with a fresh
institution-scoped authorization projection and a non-blank reason, and are
recorded as versioned correction rows. Shortage reports count only absent marks.

Outbox events follow the same aggregate order as setup and delivery:
`academic.year.created`, `academic.term.created`, `academic.programme.created`,
`academic.curriculum.created`, `academic.course.created`,
`academic.offering.created`, `academic.registration.created`,
`attendance.session.created`, then `attendance.marked`. Registration and
attendance marking are institution-scoped, idempotent, and faculty/assignment
checked; corrections are restricted to academic operators or administrators.

The synthetic university fixture at
`contracts/fixtures/academics-setup.json` records the required aggregate order
(`academic-year → term → programme → curriculum → course → offering →
registration → attendance`) and the corresponding event order for one awarding
university and two colleges. It also records inactive/cross-institution
rejection expectations. Validate its scope and ordering evidence with:

```shell
uv run --project tools --locked python -m portal_tools.checks.academics_fixture contracts
```

Successful mutations write an audit row and a non-PII outbox event in the same
transaction. Reusing an idempotency key with a different request is rejected;
retries return the original result. Correlation IDs are accepted through
`X-Correlation-Id` and generated when absent.

## Delivery and recovery

`academic_outbox` is published to `academics.events.v1` by the scheduled
publisher. Broker failures use bounded exponential retry and end in `DLQ` after
three attempts; the business transaction is never acknowledged before its
outbox row exists. Consumers claim `academic_inbox` rows in `PROCESSING` state,
acknowledge them only after the notification sink succeeds, and retry failed
delivery with the event ID as the downstream deduplication key. Registration, attendance,
correction, outbox, and inbox counters are exposed through the service's
Micrometer registry without institution or student identifiers.

Run the focused checks with:

```shell
./gradlew :services:academics-attendance-service:test
```
