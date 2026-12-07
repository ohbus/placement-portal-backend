package com.subhrodip.placementportal.assessment

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException

class AssessmentException(val error: AssessmentError) : HttpStatusException(httpStatus(error), error.name) {
    companion object {
        private fun httpStatus(error: AssessmentError): HttpStatus = when (error) {
            AssessmentError.INVALID_REQUEST,
            AssessmentError.CORRECTION_REQUIRES_REASON -> HttpStatus.BAD_REQUEST
            AssessmentError.FORBIDDEN -> HttpStatus.FORBIDDEN
            AssessmentError.NOT_FOUND,
            AssessmentError.TRANSCRIPT_UNAVAILABLE -> HttpStatus.NOT_FOUND
            AssessmentError.IDEMPOTENCY_CONFLICT,
            AssessmentError.PUBLICATION_BLOCKED -> HttpStatus.CONFLICT
            AssessmentError.DATABASE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE
        }
    }
}
