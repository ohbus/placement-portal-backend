package com.subhrodip.placementportal.document

class DocumentException(val code: Code, cause: Throwable? = null) : RuntimeException(code.name, cause) {
    constructor(code: Code) : this(code, null)
    fun code() = code
    enum class Code {
        INVALID_REQUEST, CHECKSUM_MISMATCH, STORAGE_UNAVAILABLE, SCAN_UNAVAILABLE,
        QUARANTINED, NOT_FOUND, FORBIDDEN, EXPIRED, IDEMPOTENCY_CONFLICT
    }
}
