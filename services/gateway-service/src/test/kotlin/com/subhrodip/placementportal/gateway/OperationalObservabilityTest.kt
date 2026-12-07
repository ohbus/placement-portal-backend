package com.subhrodip.placementportal.gateway

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.LoggingEvent
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.filter.ServerFilterChain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class OperationalObservabilityTest {
    @Test
    fun readinessFailsClosedWhenDependenciesAreNotReady() {
        val response = HealthController(OperationalReadiness(false)).readiness()

        assertEquals(503, response.status.code)
        assertTrue(response.body.isPresent)
        assertFalse(OperationalReadiness(true).dependenciesReady())
    }

    @Test
    fun readinessReflectsDependencyStatusAndFailures() {
        assertTrue(OperationalReadiness(clientReturning(HttpResponse.ok()), true).dependenciesReady())
        assertFalse(
            OperationalReadiness(clientReturning(HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE)), true)
                .dependenciesReady()
        )
        val failing = Proxy.newProxyInstance(
            PlatformAccessClient::class.java.classLoader,
            arrayOf(PlatformAccessClient::class.java)
        ) { _, _, _ -> throw IllegalStateException("synthetic unavailable") } as PlatformAccessClient
        assertFalse(OperationalReadiness(failing, true).dependenciesReady())
    }

    @Test
    fun healthControllerExposesLivenessAndReadyResponses() {
        val controller = HealthController(OperationalReadiness(clientReturning(HttpResponse.ok()), true))
        assertEquals("UP", controller.health()["status"])
        assertEquals("liveness", controller.liveness()["probe"])
        assertEquals(200, controller.readiness().status.code)
    }

    @Test
    fun metricsExposeBoundedPrometheusLabels() {
        val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
        val metrics = TelemetryMetrics(registry)
        metrics.record(503)

        val body = MetricsController(metrics).metrics().getBody(String::class.java).orElseThrow()
        assertTrue(body.contains("placementportal_requests_total"))
        assertTrue(body.contains("service=\"gateway-service\""))
        assertTrue(body.contains("statusClass=\"5xx\""))
        assertFalse(body.contains("X-Correlation-Id"))
    }

    @Test
    fun telemetryFilterRecordsResponseStatusAndBothMetricsRoutesScrape() {
        val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
        val metrics = TelemetryMetrics(registry)
        val filter = TelemetryRequestFilter(metrics)
        val chain = ServerFilterChain { Publishers.just(HttpResponse.status<Any>(HttpStatus.CREATED)) }

        assertEquals(201, first(filter.doFilter(HttpRequest.GET<Any>("/api/v1/test"), chain)).status.code)
        assertTrue(
            MetricsController(metrics).prometheus().getBody(String::class.java).orElseThrow()
                .contains("statusClass=\"2xx\"")
        )
    }

    @Test
    fun registryFactoryCreatesAUsablePrometheusRegistry() {
        assertTrue(PrometheusMeterRegistryFactory().prometheusMeterRegistry().scrape().isEmpty())
    }

    @Test
    fun structuredLogsRedactSecrets() {
        val redacted = StructuredJsonLayout.redact(
            "password=synthetic-secret token=abc Authorization: Bearer bearer-secret"
        )

        assertTrue(redacted.contains("password=[REDACTED]"))
        assertTrue(redacted.contains("token=[REDACTED]"))
        assertTrue(redacted.contains("Authorization=[REDACTED]"))
        assertFalse(redacted.contains("synthetic-secret"))
        assertFalse(redacted.contains("abc"))
        assertFalse(redacted.contains("bearer-secret"))
    }

    @Test
    fun structuredLogsSplitW3cTraceContext() {
        val event = LoggingEvent()
        event.level = Level.INFO
        event.loggerName = "test"
        event.message = "request complete"
        event.setMDCPropertyMap(
            mapOf(
                "correlation_id" to "00000000-0000-0000-0000-000000000001",
                "traceparent" to "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
            )
        )

        val line = StructuredJsonLayout().doLayout(event)

        assertTrue(line.contains("\"trace_id\":\"4bf92f3577b34da6a3ce929d0e0e4736\""))
        assertTrue(line.contains("\"span_id\":\"00f067aa0ba902b7\""))
        assertTrue(line.contains("\"correlation_id\":\"00000000-0000-0000-0000-000000000001\""))
    }

    @Test
    fun structuredLogsHandleExplicitFieldsAndEmptyContext() {
        val event = LoggingEvent()
        event.level = Level.INFO
        event.loggerName = "test"
        event.message = "password=synthetic"
        event.setMDCPropertyMap(mapOf("trace_id" to "trace", "span_id" to "span", "X-Correlation-Id" to "corr"))
        val layout = StructuredJsonLayout()
        layout.serviceName = "custom-service"
        val explicit = layout.doLayout(event)
        assertTrue(explicit.contains("\"service\":\"custom-service\""))
        assertTrue(explicit.contains("\"trace_id\":\"trace\""))
        assertTrue(explicit.contains("\"span_id\":\"span\""))

        val emptyContext = LoggingEvent()
        emptyContext.level = Level.INFO
        emptyContext.loggerName = "test"
        emptyContext.message = "empty context"
        emptyContext.setMDCPropertyMap(emptyMap())
        assertTrue(layout.doLayout(emptyContext).contains("\"trace_id\":\"\""))
        assertEquals("", StructuredJsonLayout.redact(null))
    }

    companion object {
        private fun clientReturning(response: HttpResponse<Map<String, String>>): PlatformAccessClient {
            return Proxy.newProxyInstance(
                PlatformAccessClient::class.java.classLoader,
                arrayOf(PlatformAccessClient::class.java)
            ) { _, _, _ -> response } as PlatformAccessClient
        }

        private fun first(publisher: Publisher<MutableHttpResponse<*>>): MutableHttpResponse<*> {
            val value = AtomicReference<MutableHttpResponse<*>>()
            val completed = CountDownLatch(1)
            publisher.subscribe(object : Subscriber<MutableHttpResponse<*>> {
                override fun onSubscribe(subscription: Subscription) {
                    subscription.request(1)
                }

                override fun onNext(response: MutableHttpResponse<*>) {
                    value.set(response)
                }

                override fun onError(throwable: Throwable) {
                    completed.countDown()
                }

                override fun onComplete() {
                    completed.countDown()
                }
            })
            if (!completed.await(2, TimeUnit.SECONDS)) {
                throw AssertionError("publisher did not complete")
            }
            return value.get()
        }
    }
}
