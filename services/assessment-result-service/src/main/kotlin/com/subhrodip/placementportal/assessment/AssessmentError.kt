package com.subhrodip.placementportal.assessment

enum class AssessmentError {
    INVALID_REQUEST,
    FORBIDDEN,
    NOT_FOUND,
    PUBLICATION_BLOCKED,
    CORRECTION_REQUIRES_REASON,
    IDEMPOTENCY_CONFLICT,
    DATABASE_UNAVAILABLE,
    TRANSCRIPT_UNAVAILABLE
}
