package com.subhrodip.placementportal.gateway;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.micronaut.context.annotation.Property;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;

import java.time.Duration;

/** Installs the local OTLP exporter when a runtime endpoint is configured. */
@Singleton
public final class GatewayTelemetry {
    private static final String INSTRUMENTATION_SCOPE = "placement-portal.gateway";
    private static volatile Tracer tracer = GlobalOpenTelemetry.getTracer(INSTRUMENTATION_SCOPE);

    private final OpenTelemetrySdk sdk;

    public GatewayTelemetry(
            @Property(name = "placementportal.telemetry.otlp-endpoint", defaultValue = "") String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            sdk = null;
            return;
        }
        OtlpGrpcSpanExporter exporter = OtlpGrpcSpanExporter.builder()
                .setEndpoint(endpoint)
                .setTimeout(Duration.ofSeconds(2))
                .build();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .setResource(resource())
                .addSpanProcessor(BatchSpanProcessor.builder(exporter)
                        .setScheduleDelay(Duration.ofMillis(200))
                        .setMaxExportBatchSize(32)
                        .build())
                .build();
        sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        tracer = sdk.getTracer(INSTRUMENTATION_SCOPE);
    }

    static Resource resource() {
        String serviceName = System.getenv().getOrDefault("OTEL_SERVICE_NAME", "gateway-service");
        return Resource.getDefault().merge(Resource.create(Attributes.of(
                AttributeKey.stringKey("service.name"), serviceName)));
    }

    static Span startServerSpan(String method, String traceparent, String correlationId) {
        SpanBuilder builder = tracer.spanBuilder("HTTP " + method)
                .setSpanKind(SpanKind.SERVER)
                .setAttribute("http.request.method", method)
                .setAttribute("placement.correlation_id", correlationId);
        if (traceparent != null) {
            String[] parts = traceparent.split("-", -1);
            SpanContext parent = SpanContext.createFromRemoteParent(
                    parts[1], parts[2], TraceFlags.fromByte((byte) Integer.parseInt(parts[3], 16)),
                    TraceState.getDefault());
            builder.setParent(Context.root().with(Span.wrap(parent)));
        }
        return builder.startSpan();
    }

    static Scope makeCurrent(Span span) {
        return span.makeCurrent();
    }

    static void markFailure(Span span) {
        span.setStatus(StatusCode.ERROR);
    }

    static String propagatedTraceparent(Span span, String fallback) {
        SpanContext context = span.getSpanContext();
        if (!context.isValid()) {
            return fallback;
        }
        return "00-" + context.getTraceId() + "-" + context.getSpanId()
                + "-" + String.format("%02x", context.getTraceFlags().asByte());
    }

    @PreDestroy
    void close() {
        if (sdk != null) {
            sdk.close();
            tracer = GlobalOpenTelemetry.getTracer(INSTRUMENTATION_SCOPE);
        }
    }
}
