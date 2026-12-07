package com.subhrodip.placementportal.access

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.LayoutBase
import com.fasterxml.jackson.core.io.JsonStringEncoder
import java.time.Instant
import java.util.regex.Pattern

class StructuredJsonLayout : LayoutBase<ILoggingEvent>() {
    var serviceName: String = "platform-access-service"

    override fun doLayout(event: ILoggingEvent): String {
        val mdc = event.mdcPropertyMap
        val correlation = value(mdc, "correlation_id", "X-Correlation-Id")
        val traceparent = mdc.getOrDefault("traceparent", "")
        val trace = if (value(mdc, "trace_id", "").isBlank()) traceId(traceparent) else value(mdc, "trace_id", "")
        var span = value(mdc, "span_id", "spanId")
        if (span.isBlank()) {
            span = spanId(traceparent)
        }
        return "{\"timestamp\":\"${Instant.ofEpochMilli(event.timeStamp)}" +
            "\",\"level\":\"${escape(event.level.toString())}" +
            "\",\"service\":\"${escape(serviceName)}" +
            "\",\"logger\":\"${escape(event.loggerName)}" +
            "\",\"trace_id\":\"${escape(trace)}" +
            "\",\"span_id\":\"${escape(span)}" +
            "\",\"correlation_id\":\"${escape(correlation)}" +
            "\",\"message\":\"${escape(redact(event.formattedMessage))}\"}\n"
    }

    companion object {
        private val SENSITIVE = Pattern.compile(
            "(?i)(password|token|secret|authorization|email|phone|aadhaar|apaar|roll_number)" +
                "[\"']?\\s*[:=]\\s*(?:\"(?:\\\\.|[^\"\\\\])*\"|'[^']*'|(?:Bearer\\s+)?[^\\s,}]+)"
        )

        internal fun redact(value: String?): String =
            SENSITIVE.matcher(value ?: "").replaceAll("$1=[REDACTED]")

        private fun value(mdc: Map<String, String>, first: String, second: String): String =
            mdc[first] ?: mdc.getOrDefault(second, "")

        private fun traceId(traceparent: String): String {
            val parts = traceparent.split("-")
            return if (parts.size == 4) parts[1] else ""
        }

        private fun spanId(traceparent: String): String {
            val parts = traceparent.split("-")
            return if (parts.size == 4) parts[2] else ""
        }

        private fun escape(value: String): String =
            String(JsonStringEncoder.getInstance().quoteAsString(value))
    }
}
