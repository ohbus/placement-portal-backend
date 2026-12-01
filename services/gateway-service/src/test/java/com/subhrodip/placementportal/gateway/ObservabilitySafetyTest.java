package com.subhrodip.placementportal.gateway;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import org.slf4j.MDC;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObservabilitySafetyTest {
    private static final String CORRELATION = "00000000-0000-0000-0000-000000000010";
    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @AfterEach
    void clearContext() { MDC.clear(); }

    @Test
    void restoresCallerContextWhenChainThrowsBeforeSubscription() {
        MDC.put("correlation_id", "outer");
        assertThrows(IllegalStateException.class, () -> new CorrelationFilter().doFilter(request(), ignored -> {
            assertEquals(CORRELATION, MDC.get("correlation_id"));
            throw new IllegalStateException("synthetic");
        }));
        assertEquals("outer", MDC.get("correlation_id"));
        assertNull(MDC.get("traceparent"));
    }

    @Test
    void restoresContextForReactiveFailureAndCancellation() {
        for (boolean cancel : new boolean[]{false, true}) {
            AtomicReference<String> observed = new AtomicReference<>();
            Publisher<MutableHttpResponse<?>> publisher = new CorrelationFilter().doFilter(request(), ignored ->
                    subscriber -> subscriber.onSubscribe(new Subscription() {
                        @Override public void request(long amount) {
                            observed.set(MDC.get("correlation_id"));
                            subscriber.onError(new IllegalStateException("synthetic"));
                        }
                        @Override public void cancel() { observed.set(MDC.get("correlation_id")); }
                    }));
            assertNull(MDC.get("correlation_id"));
            AtomicReference<Subscription> subscription = new AtomicReference<>();
            publisher.subscribe(new Subscriber<MutableHttpResponse<?>>() {
                @Override public void onSubscribe(Subscription value) { subscription.set(value); }
                @Override public void onNext(MutableHttpResponse<?> response) { }
                @Override public void onError(Throwable error) { assertEquals(CORRELATION, MDC.get("correlation_id")); }
                @Override public void onComplete() { }
            });
            if (cancel) subscription.get().cancel(); else subscription.get().request(1);
            assertEquals(CORRELATION, observed.get());
            assertNull(MDC.get("correlation_id"));
        }
    }

    @Test
    void propagatesResponseContextAcrossThreadsAndRestoresWorkerContext() throws Exception {
        MDC.put("outer", "preserved");
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Publisher<MutableHttpResponse<?>> publisher = new CorrelationFilter().doFilter(request(), ignored ->
                subscriber -> subscriber.onSubscribe(new Subscription() {
                    @Override public void request(long amount) {
                        Thread.ofPlatform().start(() -> {
                            MDC.put("worker", "preserved");
                            try {
                                subscriber.onNext(HttpResponse.ok());
                                subscriber.onComplete();
                                assertEquals("preserved", MDC.get("worker"));
                                assertNull(MDC.get("correlation_id"));
                            } catch (Throwable error) { failure.set(error); }
                            finally { MDC.clear(); finished.countDown(); }
                        });
                    }
                    @Override public void cancel() { }
                }));
        assertNull(MDC.get("correlation_id"));
        publisher.subscribe(new Subscriber<MutableHttpResponse<?>>() {
            @Override public void onSubscribe(Subscription subscription) { subscription.request(1); }
            @Override public void onNext(MutableHttpResponse<?> response) {
                assertEquals(CORRELATION, MDC.get("correlation_id"));
                assertEquals("preserved", MDC.get("outer"));
                assertEquals(CORRELATION, response.getHeaders().get("X-Correlation-Id"));
            }
            @Override public void onError(Throwable error) { failure.set(error); }
            @Override public void onComplete() { }
        });
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        assertNull(failure.get());
        assertEquals("preserved", MDC.get("outer"));
        assertNull(MDC.get("correlation_id"));
    }

    @Test
    void structuredLogEscapesAllJsonControlCharacters() throws Exception {
        LoggingEvent event = new LoggingEvent();
        String message = "synthetic\t\b\f\u0000\u001f\n\r\"\\";
        event.setMessage(message);
        event.setLoggerName("synthetic");
        event.setLevel(Level.INFO);
        event.setMDCPropertyMap(Map.of());
        String json = new StructuredJsonLayout().doLayout(event);
        assertEquals(message, new ObjectMapper().readTree(json).get("message").textValue());
    }

    @Test
    void redactsQuotedSecretsIncludingWhitespaceAndEscapedQuotes() {
        String input = "{\"password\":\"synthetic secret with spaces\",\"token\":\"escaped\\\"secret\","
                + "\"email\":\"synthetic@example.invalid\"} secret='synthetic phrase' Authorization=Bearer synthetic-token";
        String redacted = StructuredJsonLayout.redact(input);
        assertFalse(redacted.contains("synthetic"));
        assertFalse(redacted.contains("escaped"));
        assertTrue(redacted.contains("password=[REDACTED]"));
    }

    private static HttpRequest<?> request() {
        MutableHttpRequest<Object> request = HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", CORRELATION).header("traceparent", TRACE);
        return new HttpRequestWrapper<>(request) {
            @Override
            public MutableHttpRequest<Object> mutate() { return request; }
        };
    }
}
