package com.subhrodip.placementportal.access;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.LayoutBase;
import com.fasterxml.jackson.core.io.JsonStringEncoder;

import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;

public final class StructuredJsonLayout extends LayoutBase<ILoggingEvent> {
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(password|token|secret|authorization|email|phone|aadhaar|apaar|roll_number)"
                    + "[\"']?\\s*[:=]\\s*(?:\"(?:\\\\.|[^\"\\\\])*\"|'[^']*'|(?:Bearer\\s+)?[^\\s,}]+)");
    private String serviceName = "platform-access-service";

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    @Override
    public String doLayout(ILoggingEvent event) {
        Map<String, String> mdc = event.getMDCPropertyMap();
        String correlation = value(mdc, "correlation_id", "X-Correlation-Id");
        String traceparent = mdc.getOrDefault("traceparent", "");
        String trace = value(mdc, "trace_id", "").isBlank()
                ? traceId(traceparent) : value(mdc, "trace_id", "");
        String span = value(mdc, "span_id", "spanId");
        if (span.isBlank()) {
            span = spanId(traceparent);
        }
        return "{\"timestamp\":\"" + Instant.ofEpochMilli(event.getTimeStamp())
                + "\",\"level\":\"" + escape(event.getLevel().toString())
                + "\",\"service\":\"" + escape(serviceName)
                + "\",\"logger\":\"" + escape(event.getLoggerName())
                + "\",\"trace_id\":\"" + escape(trace)
                + "\",\"span_id\":\"" + escape(span)
                + "\",\"correlation_id\":\"" + escape(correlation)
                + "\",\"message\":\"" + escape(redact(event.getFormattedMessage()))
                + "\"}\n";
    }

    static String redact(String value) {
        return SENSITIVE.matcher(value == null ? "" : value).replaceAll("$1=[REDACTED]");
    }

    private static String value(Map<String, String> mdc, String first, String second) {
        String value = mdc.get(first);
        return value == null ? mdc.getOrDefault(second, "") : value;
    }

    private static String traceId(String traceparent) {
        String[] parts = traceparent.split("-", -1);
        return parts.length == 4 ? parts[1] : "";
    }

    private static String spanId(String traceparent) {
        String[] parts = traceparent.split("-", -1);
        return parts.length == 4 ? parts[2] : "";
    }

    private static String escape(String value) {
        return new String(JsonStringEncoder.getInstance().quoteAsString(value));
    }
}
