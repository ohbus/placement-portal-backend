# assessment-result-service

Assessments, examinations, marks, result approval/publication, grading, and transcripts.

Assessment owns versioned result and transcript contracts. Published results
are immutable, corrections create audited versions, and transcript artifacts
remain private, institution-scoped, and expiry-bound; marks, publication, and
document references must not place PII or document bytes in events or telemetry.
