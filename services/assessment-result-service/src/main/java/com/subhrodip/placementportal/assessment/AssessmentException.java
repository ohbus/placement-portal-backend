package com.subhrodip.placementportal.assessment;

public final class AssessmentException extends RuntimeException {
    private final AssessmentError error;

    public AssessmentException(AssessmentError error) {
        super(error.name());
        this.error = error;
    }

    public AssessmentError error() {
        return error;
    }
}
