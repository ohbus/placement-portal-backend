package com.subhrodip.placementportal.admissions;

final class AdmissionException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final AdmissionError error;

    AdmissionException(AdmissionError error) {
        this.error = error;
    }

    AdmissionError error() {
        return error;
    }
}
