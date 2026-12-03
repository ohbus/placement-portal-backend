package com.subhrodip.placementportal.gateway;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayTelemetryTest {
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void namesExportedResourceForTempoSearch() {
        assertEquals("gateway-service", GatewayTelemetry.resource()
                .getAttribute(AttributeKey.stringKey("service.name")));
    }

    @Test
    void createsChildSpanFromW3cParent() {
        GatewayTelemetry telemetry = new GatewayTelemetry("");
        String correlationId = UUID.randomUUID().toString();
        Span span = GatewayTelemetry.startServerSpan("GET", TRACEPARENT, correlationId);
        try (var ignored = GatewayTelemetry.makeCurrent(span)) {
            assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", span.getSpanContext().getTraceId());
            assertTrue(span.getSpanContext().isValid());
        } finally {
            span.end();
            telemetry.close();
        }
    }

    @Test
    void configuresBatchExporterWhenEndpointIsPresent() {
        GatewayTelemetry telemetry = new GatewayTelemetry("http://127.0.0.1:1");
        Span span = GatewayTelemetry.startServerSpan("GET", TRACEPARENT, UUID.randomUUID().toString());
        span.end();
        telemetry.close();
    }
}
