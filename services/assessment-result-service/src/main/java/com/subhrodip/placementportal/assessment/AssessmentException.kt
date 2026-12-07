package com.subhrodip.placementportal.assessment;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;

public final class AssessmentException extends HttpStatusException {
    private final AssessmentError error;

    public AssessmentException(AssessmentError error) {
        super(error == AssessmentError.FORBIDDEN ? HttpStatus.FORBIDDEN : HttpStatus.INTERNAL_SERVER_ERROR,
                error.name());
        this.error = error;
    }

    public AssessmentError error() {
        return error;
    }
}
