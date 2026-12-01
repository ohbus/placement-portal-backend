package com.subhrodip.placementportal.access;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.LoggingEvent;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.filter.ServerFilterChain;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperationalObservabilityTest {
    @Test
    void readinessFailsClosedWhenDependenciesAreNotReady() {
        HttpResponse<?> response = new HealthController(new OperationalReadiness(false)).readiness();

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody().isPresent());
        assertFalse(new OperationalReadiness(true).dependenciesReady());
    }

    @Test
    void readinessReflectsDatabaseStatusAndFailures() throws Exception {
        assertTrue(new OperationalReadiness(dataSource(true, false), true).dependenciesReady());
        assertFalse(new OperationalReadiness(dataSource(false, false), true).dependenciesReady());
        assertFalse(new OperationalReadiness(dataSource(false, true), true).dependenciesReady());
    }

    @Test
    void healthControllerExposesLivenessAndReadyResponses() {
        HealthController controller = new HealthController(new OperationalReadiness(dataSource(true, false), true));
        assertEquals("UP", controller.health().get("status"));
        assertEquals("liveness", controller.liveness().get("probe"));
        assertEquals(200, controller.readiness().getStatus().getCode());
    }

    @Test
    void metricsExposeBoundedPrometheusLabels() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        TelemetryMetrics metrics = new TelemetryMetrics(registry);
        metrics.record(503);

        String body = new MetricsController(metrics).metrics().getBody(String.class).orElseThrow();
        assertTrue(body.contains("placementportal_requests_total"));
        assertTrue(body.contains("service=\"platform-access-service\""));
        assertTrue(body.contains("statusClass=\"5xx\""));
        assertFalse(body.contains("X-Correlation-Id"));
    }

    @Test
    void telemetryFilterRecordsResponseStatusAndBothMetricsRoutesScrape() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        TelemetryMetrics metrics = new TelemetryMetrics(registry);
        TelemetryRequestFilter filter = new TelemetryRequestFilter(metrics);
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.status(HttpStatus.CREATED));

        assertEquals(201, first(filter.doFilter(HttpRequest.GET("/api/v1/test"), chain))
                .getStatus().getCode());
        assertTrue(new MetricsController(metrics).prometheus().getBody(String.class).orElseThrow()
                .contains("statusClass=\"2xx\""));
    }

    @Test
    void registryFactoryCreatesAUsablePrometheusRegistry() {
        assertTrue(new PrometheusMeterRegistryFactory().prometheusMeterRegistry().scrape().isEmpty());
    }

    @Test
    void structuredLogsRedactSecrets() {
        String redacted = StructuredJsonLayout.redact(
                "password=synthetic-secret token=abc Authorization: Bearer bearer-secret");

        assertTrue(redacted.contains("password=[REDACTED]"));
        assertTrue(redacted.contains("token=[REDACTED]"));
        assertTrue(redacted.contains("Authorization=[REDACTED]"));
        assertFalse(redacted.contains("synthetic-secret"));
        assertFalse(redacted.contains("abc"));
        assertFalse(redacted.contains("bearer-secret"));
    }

    @Test
    void structuredLogsSplitW3cTraceContext() {
        LoggingEvent event = new LoggingEvent();
        event.setLevel(Level.INFO);
        event.setLoggerName("test");
        event.setMessage("request complete");
        event.setMDCPropertyMap(Map.of(
                "correlation_id", "00000000-0000-0000-0000-000000000001",
                "traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));

        String line = new StructuredJsonLayout().doLayout(event);

        assertTrue(line.contains("\"trace_id\":\"4bf92f3577b34da6a3ce929d0e0e4736\""));
        assertTrue(line.contains("\"span_id\":\"00f067aa0ba902b7\""));
        assertTrue(line.contains("\"correlation_id\":\"00000000-0000-0000-0000-000000000001\""));
    }

    @Test
    void structuredLogsHandleExplicitFieldsAndEmptyContext() {
        LoggingEvent event = new LoggingEvent();
        event.setLevel(Level.INFO);
        event.setLoggerName("test");
        event.setMessage("password=synthetic");
        event.setMDCPropertyMap(Map.of("trace_id", "trace", "span_id", "span", "X-Correlation-Id", "corr"));
        StructuredJsonLayout layout = new StructuredJsonLayout();
        layout.setServiceName("custom-service");
        String explicit = layout.doLayout(event);
        assertTrue(explicit.contains("\"service\":\"custom-service\""));
        assertTrue(explicit.contains("\"trace_id\":\"trace\""));
        assertTrue(explicit.contains("\"span_id\":\"span\""));

        LoggingEvent emptyContext = new LoggingEvent();
        emptyContext.setLevel(Level.INFO);
        emptyContext.setLoggerName("test");
        emptyContext.setMessage("empty context");
        emptyContext.setMDCPropertyMap(Map.of());
        assertTrue(layout.doLayout(emptyContext).contains("\"trace_id\":\"\""));
        assertEquals("", StructuredJsonLayout.redact(null));
    }

    private static DataSource dataSource(boolean valid, boolean fail) {
        Connection connection = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("isValid".equals(method.getName())) {
                        if (fail) {
                            throw new SQLException("synthetic unavailable");
                        }
                        return valid;
                    }
                    if ("close".equals(method.getName())) {
                        return null;
                    }
                    return null;
                });
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> "getConnection".equals(method.getName()) ? connection : null);
    }

    private static MutableHttpResponse<?> first(Publisher<MutableHttpResponse<?>> publisher) {
        AtomicReference<MutableHttpResponse<?>> value = new AtomicReference<>();
        CountDownLatch completed = new CountDownLatch(1);
        publisher.subscribe(new Subscriber<>() {
            @Override public void onSubscribe(Subscription subscription) { subscription.request(1); }
            @Override public void onNext(MutableHttpResponse<?> response) { value.set(response); }
            @Override public void onError(Throwable throwable) { completed.countDown(); }
            @Override public void onComplete() { completed.countDown(); }
        });
        try {
            if (!completed.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("publisher did not complete");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
        return value.get();
    }
}
