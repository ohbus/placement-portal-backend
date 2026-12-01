package com.subhrodip.placementportal.communication;

public final class NoticeException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Code {
        INVALID_REQUEST,
        FORBIDDEN,
        IDEMPOTENCY_CONFLICT,
        NOT_FOUND,
        STORAGE_UNAVAILABLE,
        ADAPTER_UNAVAILABLE,
        RETRY_EXHAUSTED
    }

    private final Code code;

    public NoticeException(Code code) {
        super(code.name());
        this.code = code;
    }

    public NoticeException(Code code, Throwable cause) {
        super(code.name(), cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
