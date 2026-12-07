package com.subhrodip.placementportal.errors

import java.time.Instant
import java.util.UUID

data class ProblemDetails(
    val type: String, val title: String, val status: Int, val detail: String, val instance: String?, val code: String,
    val numericCode: Int, val errorName: String, val source: String, val requestId: UUID, val timestamp: Instant,
    val correlationId: UUID, val messageKey: String?, val violations: List<Violation>?,
) {
    init {
        require(type.isNotBlank()) { "type is required" }; require(title.isNotBlank()) { "title is required" }
        require(detail.isNotBlank() && detail.length <= 512) { "detail is required or too long" }
        require(code.isNotBlank()) { "code is required" }; require(errorName.isNotBlank()) { "errorName is required" }
        require(source.isNotBlank() && source.length <= 80) { "source is required or too long" }
        require(status in 400..599) { "status must be a 4xx or 5xx status" }
        require(numericCode in 100_000..999_999) { "numericCode must be a six-digit value" }
        require((violations ?: emptyList()).size <= 50) { "violations are limited to 50 entries" }
    }
    fun type() = type
    fun title() = title
    fun status() = status
    fun detail() = detail
    fun instance() = instance
    fun code() = code
    fun numericCode() = numericCode
    fun errorName() = errorName
    fun source() = source
    fun requestId() = requestId
    fun timestamp() = timestamp
    fun correlationId() = correlationId
    fun messageKey() = messageKey
    fun violations() = violations ?: emptyList()
    class Violation(val field: String, val message: String, val messageKey: String?, rejected: String?) {
        val rejectedValue: String? = SensitiveDataSanitizer.sanitize(field, rejected)
        init {
            require(field.isNotBlank() && field.length <= 256) { "field is required or too long" }
            require(message.isNotBlank() && message.length <= 512) { "message is required or too long" }
            require(messageKey == null || messageKey.length <= 160) { "messageKey is too long" }
        }
        fun field() = field
        fun message() = message
        fun messageKey() = messageKey
        fun rejectedValue() = rejectedValue

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Violation) return false
            return field == other.field && message == other.message && messageKey == other.messageKey && rejectedValue == other.rejectedValue
        }

        override fun hashCode(): Int {
            var result = field.hashCode()
            result = 31 * result + message.hashCode()
            result = 31 * result + (messageKey?.hashCode() ?: 0)
            result = 31 * result + (rejectedValue?.hashCode() ?: 0)
            return result
        }
    }
}
