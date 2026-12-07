package com.subhrodip.placementportal.errors

import java.util.regex.Pattern

data class ErrorDefinition(
    val code: String,
    val numericCode: Int,
    val errorName: String,
    val title: String,
    val safeDetail: String,
    val messageKey: String?,
    val httpStatus: Int,
    val source: String,
    val owner: String,
    val runbook: String,
    val severity: ErrorSeverity,
    val retryPolicy: RetryPolicy,
    val disclosurePolicy: DisclosurePolicy,
    val layer: ErrorLayer,
    val category: ErrorCategory,
) {
    init {
        require(code.isNotBlank()) { "code is required" }
        require(numericCode in 100_000..999_999) { "numericCode must be a six-digit value" }
        require(errorName.isNotBlank()) { "errorName is required" }
        require(ERROR_NAME.matcher(errorName).matches()) { "errorName must be SCREAMING_SNAKE_CASE" }
        require(title.isNotBlank() && title.length <= 160) { "title is required or too long" }
        require(safeDetail.isNotBlank() && safeDetail.length <= 512) { "safeDetail is required or too long" }
        require(messageKey == null || messageKey.isBlank() || MESSAGE_KEY.matcher(messageKey).matches()) { "messageKey has an invalid format" }
        require(httpStatus in 400..599) { "httpStatus must be a 4xx or 5xx status" }
        require(source.isNotBlank() && source.length <= 80) { "source is required or too long" }
        require(owner.isNotBlank() && owner.length <= 120) { "owner is required or too long" }
        require(runbook.isNotBlank() && runbook.length <= 200) { "runbook is required or too long" }
    }

    companion object {
        private val ERROR_NAME = Pattern.compile("[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*")
        private val MESSAGE_KEY = Pattern.compile("[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*")
    }

    fun code() = code
    fun numericCode() = numericCode
    fun errorName() = errorName
    fun title() = title
    fun safeDetail() = safeDetail
    fun messageKey() = messageKey
    fun httpStatus() = httpStatus
    fun source() = source
    fun owner() = owner
    fun runbook() = runbook
    fun severity() = severity
    fun retryPolicy() = retryPolicy
    fun disclosurePolicy() = disclosurePolicy
    fun layer() = layer
    fun category() = category
}
