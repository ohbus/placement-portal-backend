package com.subhrodip.placementportal.errors

import java.util.Locale

class SensitiveDataSanitizer private constructor() {
    companion object {
        const val REDACTED = "[REDACTED]"
        private const val MAX_LENGTH = 128
        @JvmStatic fun sanitize(field: String?, value: String?): String? {
            if (value == null) return null
            val trimmed = value.trim()
            val normalizedField = field?.lowercase(Locale.ROOT) ?: ""
            if (isSensitiveField(normalizedField) || trimmed.startsWith("Bearer ", true)) return REDACTED
            val emailAt = trimmed.indexOf('@')
            if (emailAt > 0 && emailAt < trimmed.length - 1 && !trimmed.substring(emailAt + 1).contains(' ')) return REDACTED
            return truncate(trimmed)
        }
        @JvmStatic fun truncate(value: String?): String? = if (value == null || value.length <= MAX_LENGTH) value else value.substring(0, MAX_LENGTH - 1) + "…"
        private fun isSensitiveField(field: String) = field.contains("password") || field.contains("token") || field.contains("secret") ||
            field.contains("authorization") || field.contains("cookie") || field.endsWith("key") || field.contains("credential") ||
            field.contains("stack") || field.contains("cause") || field == "message" || field.contains("sql")
    }
}
