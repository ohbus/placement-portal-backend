package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.ProblemDetails
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.filter.ServerFilterChain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class PlatformContextFilterTest {
    @Test
    fun rejectsMissingEitherContextBeforeCallingRoute() {
        var response = first(
            PlatformContextFilter().doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions"),
                neverCalled()
            )
        )

        assertMalformed(response)

        response = first(
            PlatformContextFilter().doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions").header("X-Correlation-Id", CORRELATION_ID),
                neverCalled()
            )
        )

        assertMalformed(response)
    }

    @Test
    fun rejectsMalformedContextBeforeCallingRoute() {
        val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .header("X-Correlation-Id", CORRELATION_ID)
            .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-0g")

        var response = first(PlatformContextFilter().doFilter(request, neverCalled()))

        assertMalformed(response)

        response = first(
            PlatformContextFilter().doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions")
                    .header("X-Correlation-Id", "1-1-1-1-1")
                    .header("traceparent", TRACEPARENT),
                neverCalled()
            )
        )

        assertMalformed(response)
    }

    @Test
    fun preservesValidContextAndLeavesHealthProbeUnaffected() {
        val filter = PlatformContextFilter()
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        val validResponse = first(
            filter.doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions")
                    .header("X-Correlation-Id", CORRELATION_ID)
                    .header("traceparent", TRACEPARENT),
                chain
            )
        )
        assertEquals(200, validResponse.status.code)
        assertEquals(200, first(filter.doFilter(HttpRequest.GET<Any>("/api/v1/health"), chain)).status.code)
    }

    @Test
    fun leavesAllOperationalProbesUnaffectedWithoutRequestContext() {
        val filter = PlatformContextFilter()
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        for (path in arrayOf("/api/v1/health", "/api/v1/liveness", "/api/v1/readiness", "/api/v1/metrics", "/prometheus")) {
            assertEquals(200, first(filter.doFilter(HttpRequest.GET<Any>(path), chain)).status.code, path)
        }
    }

    @Test
    fun preservesValidCorrelationInMalformedProblemAndUsesResponseOnlyIdWithoutOne() {
        val malformedTrace = first(
            PlatformContextFilter().doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions")
                    .header("X-Correlation-Id", CORRELATION_ID)
                    .header("traceparent", "invalid"),
                neverCalled()
            )
        )
        val withCorrelation = malformedTrace.body() as ProblemDetails
        assertEquals(CORRELATION_ID, withCorrelation.requestId().toString())
        assertEquals(CORRELATION_ID, withCorrelation.correlationId().toString())

        val withoutCorrelation = first(
            PlatformContextFilter().doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions"),
                neverCalled()
            )
        ).body() as ProblemDetails
        assertNotNull(withoutCorrelation.requestId())
        assertEquals(withoutCorrelation.requestId(), withoutCorrelation.correlationId())
    }

    companion object {
        private const val CORRELATION_ID = "00000000-0000-0000-0000-000000000010"
        private const val TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"

        private fun assertMalformed(response: MutableHttpResponse<*>) {
            assertEquals(400, response.status.code)
            assertEquals("application/problem+json", response.contentType.orElseThrow().toString())
            assertEquals("MALFORMED_REQUEST", (response.body() as ProblemDetails).errorName())
        }

        private fun neverCalled(): ServerFilterChain = ServerFilterChain {
            throw AssertionError("route should not be called")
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
            return value.get().also { assertNotNull(it) }
        }
    }
}
