package com.subhrodip.placementportal.communication

class NoticeException(val code: Code, cause: Throwable? = null) : RuntimeException(code.name, cause) {
    constructor(code: Code) : this(code, null)
    enum class Code { INVALID_REQUEST, FORBIDDEN, IDEMPOTENCY_CONFLICT, NOT_FOUND, STORAGE_UNAVAILABLE, ADAPTER_UNAVAILABLE, RETRY_EXHAUSTED }
    fun code() = code
}
