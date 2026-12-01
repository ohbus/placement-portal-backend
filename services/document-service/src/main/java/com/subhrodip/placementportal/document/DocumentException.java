package com.subhrodip.placementportal.document;

public final class DocumentException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Code {
        INVALID_REQUEST,
        CHECKSUM_MISMATCH,
        UNSUPPORTED_TYPE,
        STORAGE_UNAVAILABLE,
        SCAN_UNAVAILABLE,
        QUARANTINED,
        NOT_FOUND,
        FORBIDDEN,
        EXPIRED,
        IDEMPOTENCY_CONFLICT
    }

    private final Code code;

    public DocumentException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
