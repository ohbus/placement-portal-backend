package com.subhrodip.placementportal.finance

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.LayoutBase
import com.fasterxml.jackson.core.io.JsonStringEncoder
import java.time.Instant

/** Finance service log layout; business messages are already bounded by FinanceStructuredLog. */
class StructuredJsonLayout : LayoutBase<ILoggingEvent>() {
    override fun doLayout(event: ILoggingEvent): String {
        val message = SENSITIVE.replace(event.formattedMessage ?: "") { "${it.groupValues[1]}=[REDACTED]" }
        return "{\"timestamp\":\"${Instant.ofEpochMilli(event.timeStamp)}\",\"level\":\"${escape(event.level.toString())}\",\"service\":\"finance-service\",\"logger\":\"${escape(event.loggerName)}\",\"message\":\"${escape(message)}\"}\n"
    }

    private fun escape(value: String?) = String(JsonStringEncoder.getInstance().quoteAsString(value ?: ""))

    private companion object {
        val SENSITIVE = Regex("(?i)(password|token|secret|authorization|email|phone|aadhaar|apaar|roll_number)[\\\"']?\\s*[:=]\\s*(?:\\\"(?:\\\\.|[^\\\"\\\\])*\\\"|'[^']*'|(?:Bearer\\s+)?[^\\s,}]+)")
    }
}
