package com.subhrodip.placementportal.access;

import io.micronaut.core.annotation.Order;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Singleton;
import org.slf4j.MDC;
import io.micronaut.context.propagation.slf4j.MdcPropagationContext;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import io.micronaut.core.propagation.PropagatedContext;
import java.util.HashMap;
import java.util.Map;
import org.reactivestreams.Publisher;

@Singleton
@Filter("/api/v1/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class PlatformContextFilter implements HttpServerFilter {
    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        if (isOperationalProbe(request.getPath())) {
            return chain.proceed(request);
        }

        PlatformContextValidator.Validation context = PlatformContextValidator.validate(
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"));
        if (!context.valid()) {
            return Publishers.just(PlatformContextValidator.malformed(context));
        }
        String traceparent = request.getHeaders().get("traceparent");
        Map<String, String> mdc = new HashMap<>();
        Map<String, String> previous = MDC.getCopyOfContextMap();
        if (previous != null) {
            mdc.putAll(previous);
        }
        mdc.put("correlation_id", context.correlationId().toString());
        mdc.put("traceparent", traceparent);
        PropagatedContext propagation = PropagatedContext.getOrEmpty().plus(new MdcPropagationContext(mdc));
        Publisher<MutableHttpResponse<?>> response = propagation.propagate(() ->
                Publishers.map(chain.proceed(request), value ->
                        value.header("X-Correlation-Id", context.correlationId().toString())
                                .header("traceparent", traceparent)));
        return subscriber -> propagation.propagate(() ->
                response.subscribe(new Subscriber<>() {
                    @Override public void onSubscribe(Subscription subscription) {
                        propagation.propagate(() -> subscriber.onSubscribe(new Subscription() {
                            @Override public void request(long amount) {
                                propagation.propagate(() -> subscription.request(amount));
                            }
                            @Override public void cancel() {
                                propagation.propagate(subscription::cancel);
                            }
                        }));
                    }
                    @Override public void onNext(MutableHttpResponse<?> value) {
                        propagation.propagate(() -> subscriber.onNext(value));
                    }
                    @Override public void onError(Throwable error) {
                        propagation.propagate(() -> subscriber.onError(error));
                    }
                    @Override public void onComplete() {
                        propagation.propagate(subscriber::onComplete);
                    }
                }));
    }

    private static boolean isOperationalProbe(String path) {
        return "/api/v1/health".equals(path)
                || "/api/v1/liveness".equals(path)
                || "/api/v1/readiness".equals(path)
                || "/api/v1/metrics".equals(path)
                || "/prometheus".equals(path);
    }
}
