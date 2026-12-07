package com.subhrodip.placementportal.errors

import java.util.Collections
import java.util.LinkedHashMap
import java.util.Objects
import java.util.regex.Pattern

class ErrorDiagnostics private constructor(values: Map<String, String>) {
    val values: Map<String, String> = Collections.unmodifiableMap(values)
    fun values() = values

    companion object {
        private const val MAX_ENTRIES = 8
        private val KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}")
        @JvmStatic fun empty() = ErrorDiagnostics(emptyMap())
        @JvmStatic fun of(input: Map<String, String>): ErrorDiagnostics {
            Objects.requireNonNull(input, "input")
            require(input.size <= MAX_ENTRIES) { "diagnostics are limited to $MAX_ENTRIES entries" }
            val sanitized = LinkedHashMap<String, String>()
            input.entries.forEach { entry ->
                val key = entry.key as String?
                require(key != null && KEY.matcher(key).matches()) { "diagnostic key has an invalid format" }
                sanitized[key] = SensitiveDataSanitizer.sanitize(key, Objects.requireNonNull(entry.value, "diagnostic value"))!!
            }
            return ErrorDiagnostics(sanitized)
        }
    }
}
