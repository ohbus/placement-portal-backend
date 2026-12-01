package com.subhrodip.placementportal.academics;

public final class AcademicException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final String code;

    public AcademicException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
