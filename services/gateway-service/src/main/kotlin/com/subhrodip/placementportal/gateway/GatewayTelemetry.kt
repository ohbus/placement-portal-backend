package com.subhrodip.placementportal.gateway

import io.micronaut.context.annotation.Property
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.context.Context
import io.opentelemetry.context.Scope
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.resources.Resource
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import java.time.Duration

/** Installs the local OTLP exporter when a runtime endpoint is configured. */
@Singleton
class GatewayTelemetry(
    @Property(name = "placementportal.telemetry.otlp-endpoint", defaultValue = "") endpoint: String?
) {
    private val sdk: OpenTelemetrySdk?

    init {
        if (endpoint.isNullOrBlank()) {
            sdk = null
        } else {
            val exporter = OtlpGrpcSpanExporter.builder()
                .setEndpoint(endpoint)
                .setTimeout(Duration.ofSeconds(2))
                .build()
            val provider = SdkTracerProvider.builder()
                .setResource(resource())
                .addSpanProcessor(
                    BatchSpanProcessor.builder(exporter)
                        .setScheduleDelay(Duration.ofMillis(200))
                        .setMaxExportBatchSize(32)
                        .build()
                )
                .build()
            sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build()
            tracer = sdk.getTracer(INSTRUMENTATION_SCOPE)
        }
    }

    @PreDestroy
    internal fun close() {
        if (sdk != null) {
            sdk.close()
            tracer = GlobalOpenTelemetry.getTracer(INSTRUMENTATION_SCOPE)
        }
    }

    companion object {
        private const val INSTRUMENTATION_SCOPE = "placement-portal.gateway"

        @Volatile
        private var tracer: Tracer = GlobalOpenTelemetry.getTracer(INSTRUMENTATION_SCOPE)

        internal fun resource(): Resource {
            val serviceName = System.getenv().getOrDefault("OTEL_SERVICE_NAME", "gateway-service")
            return Resource.getDefault().merge(
                Resource.create(Attributes.of(AttributeKey.stringKey("service.name"), serviceName))
            )
        }

        internal fun startServerSpan(method: String, traceparent: String?, correlationId: String): Span {
            val builder = tracer.spanBuilder("HTTP $method")
                .setSpanKind(SpanKind.SERVER)
                .setAttribute("http.request.method", method)
                .setAttribute("placement.correlation_id", correlationId)
            if (traceparent != null) {
                val parts = traceparent.split("-")
                val parent = SpanContext.createFromRemoteParent(
                    parts[1],
                    parts[2],
                    TraceFlags.fromByte(parts[3].toInt(16).toByte()),
                    TraceState.getDefault()
                )
                builder.setParent(Context.root().with(Span.wrap(parent)))
            }
            return builder.startSpan()
        }

        internal fun makeCurrent(span: Span): Scope = span.makeCurrent()

        internal fun markFailure(span: Span) {
            span.setStatus(StatusCode.ERROR)
        }

        internal fun propagatedTraceparent(span: Span, fallback: String): String {
            val context = span.spanContext
            if (!context.isValid) {
                return fallback
            }
            return "00-${context.traceId}-${context.spanId}-${"%02x".format(context.traceFlags.asByte())}"
        }
    }
}
