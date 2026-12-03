# assessment-result-service

Assessments, examinations, marks, result approval/publication, grading, and transcripts.

Assessment owns versioned result and transcript contracts. Published results
are immutable, corrections create audited versions, and transcript artifacts
remain private, institution-scoped, and expiry-bound; marks, publication, and
document references must not place PII or document bytes in events or telemetry.

## State and grading rules

Assessment marks move through `ENTERED → REVIEWED → MODERATED → APPROVED`;
publication accepts only `APPROVED` marks. A scheme may declare named component
weights, which must be positive and total 100%; the legacy single-mark command
is stored as an `overall: 100` component. Grades use the published mark and
scheme pass/max marks (`A` ≥ 90%, `B` ≥ 80%, `C` ≥ 70%, `D` ≥ 60%, `E` ≥ 50%,
otherwise `F`). SGPA is the grade point for the published result and CGPA is the
average of each examination's latest published version.

`POST /api/v1/assessment/results/{institutionId}/{examinationId}/{studentId}/publish`
requires institution scope, recent MFA, an idempotency key, and a reason.
Corrections create a new audited version and retain the prior publication.
Transcript generation returns only a private expiring reference; the synthetic
publication/correction scenario is in
`contracts/fixtures/published-result-correction.json` and the executable
PostgreSQL coverage is in `AssessmentServicePostgresTest`.

When publication, correction, or transcript generation supplies valid W3C trace
context, the outbox event and its transactionally paired audit row retain the
same correlation ID and traceparent. Missing or malformed context is rejected
before mutation.
