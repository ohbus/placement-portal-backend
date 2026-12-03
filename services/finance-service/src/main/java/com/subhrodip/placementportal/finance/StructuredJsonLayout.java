package com.subhrodip.placementportal.finance;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.LayoutBase;
import com.fasterxml.jackson.core.io.JsonStringEncoder;

import java.time.Instant;
import java.util.regex.Pattern;

/** Finance service log layout; business messages are already bounded by FinanceStructuredLog. */
public final class StructuredJsonLayout extends LayoutBase<ILoggingEvent> {
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(password|token|secret|authorization|email|phone|aadhaar|apaar|roll_number)"
                    + "[\"']?\\s*[:=]\\s*(?:\"(?:\\\\.|[^\"\\\\])*\"|'[^']*'|(?:Bearer\\s+)?[^\\s,}]+)");

    @Override
    public String doLayout(ILoggingEvent event) {
        String message = SENSITIVE.matcher(event.getFormattedMessage() == null ? "" : event.getFormattedMessage())
                .replaceAll("$1=[REDACTED]");
        return "{\"timestamp\":\"" + Instant.ofEpochMilli(event.getTimeStamp())
                + "\",\"level\":\"" + escape(event.getLevel().toString())
                + "\",\"service\":\"finance-service\",\"logger\":\""
                + escape(event.getLoggerName()) + "\",\"message\":\"" + escape(message) + "\"}\n";
    }

    private static String escape(String value) {
        return new String(JsonStringEncoder.getInstance().quoteAsString(value));
    }
}
