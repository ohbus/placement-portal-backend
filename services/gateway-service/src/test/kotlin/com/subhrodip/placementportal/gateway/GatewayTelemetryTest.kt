package com.subhrodip.placementportal.gateway

import io.opentelemetry.api.common.AttributeKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

internal class GatewayTelemetryTest {
    @Test
    fun namesExportedResourceForTempoSearch() {
        assertEquals(
            "gateway-service",
            GatewayTelemetry.resource().getAttribute(AttributeKey.stringKey("service.name"))
        )
    }

    @Test
    fun createsChildSpanFromW3cParent() {
        val telemetry = GatewayTelemetry("")
        val correlationId = UUID.randomUUID().toString()
        val span = GatewayTelemetry.startServerSpan("GET", TRACEPARENT, correlationId)
        try {
            GatewayTelemetry.makeCurrent(span).use {
                assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", span.spanContext.traceId)
                assertTrue(span.spanContext.isValid)
            }
        } finally {
            span.end()
            telemetry.close()
        }
    }

    @Test
    fun configuresBatchExporterWhenEndpointIsPresent() {
        val telemetry = GatewayTelemetry("http://127.0.0.1:1")
        val span = GatewayTelemetry.startServerSpan("GET", TRACEPARENT, UUID.randomUUID().toString())
        span.end()
        telemetry.close()
    }

    companion object {
        private const val TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
    }
}
