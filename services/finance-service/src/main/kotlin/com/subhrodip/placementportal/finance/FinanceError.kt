package com.subhrodip.placementportal.finance

enum class FinanceError {
    FORBIDDEN,
    INVALID_REQUEST,
    NOT_FOUND,
    CONCESSION_INVALID,
    IDEMPOTENCY_CONFLICT,
    PAYMENT_FAILED,
    CALLBACK_CONFLICT,
    QUARANTINED,
    STORAGE_UNAVAILABLE
}
