package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.context.propagation.slf4j.MdcPropagationContext;
import io.micronaut.core.annotation.Order;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import org.slf4j.MDC;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

import java.util.UUID;
import java.util.regex.Pattern;

@Singleton
@Filter("/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class CorrelationFilter implements HttpServerFilter {
    private static final Pattern TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
    private static final Logger LOG = LoggerFactory.getLogger(CorrelationFilter.class);

    public CorrelationFilter() {
    }

    @Inject
    public CorrelationFilter(GatewayTelemetry ignored) {
    }

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        String correlationId = request.getHeaders().get("X-Correlation-Id");
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        } else {
            if (!isCanonicalUuid(correlationId)) {
                return Publishers.just(ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST, UUID.randomUUID().toString()));
            }
        }

        String traceparent = request.getHeaders().get("traceparent");
        if (traceparent != null && !isValidTraceparent(traceparent)) {
            return Publishers.just(ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST, correlationId));
        }

        String finalCorrelationId = correlationId;
        String requestedTraceparent = traceparent == null ? newTraceparent() : traceparent;
        Span span = GatewayTelemetry.startServerSpan(request.getMethodName(), requestedTraceparent, finalCorrelationId);
        String finalTraceparent = GatewayTelemetry.propagatedTraceparent(span, requestedTraceparent);
        HttpRequest<?> enriched = request.mutate()
                .header("X-Correlation-Id", finalCorrelationId)
                .header("traceparent", finalTraceparent);
        String traceId = span.getSpanContext().getTraceId();
        String spanId = span.getSpanContext().getSpanId();
        Map<String, String> mdc = new HashMap<>();
        Map<String, String> previous = MDC.getCopyOfContextMap();
        if (previous != null) {
            mdc.putAll(previous);
        }
        mdc.put("correlation_id", finalCorrelationId);
        mdc.put("traceparent", finalTraceparent);
        if (!traceId.isBlank()) {
            mdc.put("trace_id", traceId);
            mdc.put("span_id", spanId);
        }
        PropagatedContext propagation = PropagatedContext.getOrEmpty().plus(new MdcPropagationContext(mdc));
        Publisher<MutableHttpResponse<?>> response = propagation.propagate(() -> {
            try (Scope ignored = GatewayTelemetry.makeCurrent(span)) {
                LOG.info("request received correlation_id={}", finalCorrelationId);
                return Publishers.map(chain.proceed(enriched), value ->
                        value.header("X-Correlation-Id", finalCorrelationId)
                                .header("traceparent", finalTraceparent));
            } catch (RuntimeException exception) {
                GatewayTelemetry.markFailure(span);
                span.end();
                throw exception;
            }
        });
        return subscriber -> propagation.propagate(() ->
                response.subscribe(new Subscriber<>() {
                    @Override public void onSubscribe(Subscription subscription) {
                        propagation.propagate(() -> subscriber.onSubscribe(new Subscription() {
                            @Override public void request(long amount) {
                                propagation.propagate(() -> subscription.request(amount));
                            }
                            @Override public void cancel() {
                                propagation.propagate(subscription::cancel);
                                span.end();
                            }
                        }));
                    }
                    @Override public void onNext(MutableHttpResponse<?> value) {
                        propagation.propagate(() -> subscriber.onNext(value));
                    }
                    @Override public void onError(Throwable error) {
                        GatewayTelemetry.markFailure(span);
                        span.end();
                        propagation.propagate(() -> subscriber.onError(error));
                    }
                    @Override public void onComplete() {
                        span.end();
                        propagation.propagate(subscriber::onComplete);
                    }
                }));
    }

    private static String newTraceparent() {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return "00-" + traceId + "-" + spanId + "-01";
    }

    private static boolean isCanonicalUuid(String value) {
        try {
            UUID uuid = UUID.fromString(value);
            return uuid.toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static boolean isValidTraceparent(String value) {
        if (!TRACEPARENT.matcher(value).matches()) {
            return false;
        }
        String[] parts = value.split("-");
        if (!"00".equals(parts[0]) || "ff".equals(parts[0])) {
            return false;
        }
        return !isAllZero(parts[1]) && !isAllZero(parts[2]);
    }

    private static boolean isAllZero(String value) {
        return value.chars().allMatch(character -> character == '0');
    }
}
