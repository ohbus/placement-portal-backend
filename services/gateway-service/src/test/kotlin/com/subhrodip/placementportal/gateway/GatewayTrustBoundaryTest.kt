package com.subhrodip.placementportal.gateway

import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpAttributes
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.exceptions.ReadTimeoutException
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class GatewayTrustBoundaryTest {
    @Test
    fun rejectsMalformedTraceparentBeforeCallingTheRoute() {
        val filter = CorrelationFilter()
        val request = HttpRequest.GET<Any>("/api/v1/health")
            .header("traceparent", "not-a-trace")

        val response = first(filter.doFilter(request, neverCalled()))

        assertEquals(400, response.status.code)
        assertEquals("application/problem+json", response.contentType.orElseThrow().toString())
    }

    @Test
    fun rejectsZeroTraceAndSpanIdsBeforeCallingTheRoute() {
        val filter = CorrelationFilter()
        val request = HttpRequest.GET<Any>("/api/v1/health")
            .header("traceparent", "00-00000000000000000000000000000001-0000000000000000-01")

        val response = first(filter.doFilter(request, neverCalled()))

        assertEquals(400, response.status.code)
    }

    @Test
    fun rejectsZeroTraceIdBeforeCallingTheRoute() {
        val filter = CorrelationFilter()
        val request = HttpRequest.GET<Any>("/api/v1/health")
            .header("traceparent", "00-00000000000000000000000000000000-0000000000000001-01")

        val response = first(filter.doFilter(request, neverCalled()))

        assertEquals(400, response.status.code)
    }

    @Test
    fun rejectsForbiddenTraceparentVersionBeforeCallingTheRoute() {
        val filter = CorrelationFilter()
        val request = HttpRequest.GET<Any>("/api/v1/health")
            .header("traceparent", "ff-0123456789abcdef0123456789abcdef-0123456789abcdef-01")

        val response = first(filter.doFilter(request, neverCalled()))

        assertEquals(400, response.status.code)
    }

    @Test
    fun rejectsNonCanonicalCorrelationIdsBeforeCallingTheRoute() {
        val filter = CorrelationFilter()
        val request = HttpRequest.GET<Any>("/api/v1/health")
            .header("X-Correlation-Id", "{00000000-0000-0000-0000-000000000001}")

        val response = first(filter.doFilter(request, neverCalled()))

        assertEquals(400, response.status.code)
    }

    @Test
    fun mapsMalformedDownstreamProblemToGovernedDependencyError() {
        val handler = ProblemDownstreamExceptionHandler()
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.badRequest<Any>()
                .contentType("application/problem+json")
                .body("{\"errorName\":\"ACCESS_DENIED\",\"detail\":\"leak\"}")
        )

        val response = handler.handle(
            HttpRequest.GET<Any>("/api/v1/health").header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"),
            exception
        )

        assertEquals(503, response.status.code)
        assertTrue(response.body.orElseThrow().toString().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    fun mapsConnectionFailureToGovernedDependencyError() {
        val response = ProblemDownstreamExceptionHandler().handle(
            HttpRequest.GET<Any>("/api/v1/health"),
            HttpClientException("connection refused")
        )

        assertEquals(503, response.status.code)
        assertTrue(response.body.orElseThrow().toString().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    fun mapsReadTimeoutToGovernedDependencyError() {
        val response = ProblemDownstreamExceptionHandler().handle(
            HttpRequest.GET<Any>("/api/v1/health"),
            ReadTimeoutException.TIMEOUT_EXCEPTION
        )

        assertEquals(503, response.status.code)
        assertTrue(response.body.orElseThrow().toString().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    fun configuresBoundedPlatformClientTimeouts() {
        val configuration = String(
            GatewayTrustBoundaryTest::class.java.getResourceAsStream("/application.yml")!!.readAllBytes(),
            StandardCharsets.UTF_8
        )

        assertTrue(configuration.contains("connect-timeout: \${PLATFORM_ACCESS_CONNECT_TIMEOUT:2s}"))
        assertTrue(configuration.contains("read-timeout: \${PLATFORM_ACCESS_READ_TIMEOUT:5s}"))
        assertTrue(configuration.contains("request-timeout: \${PLATFORM_ACCESS_REQUEST_TIMEOUT:6s}"))
    }

    @Test
    fun forwardsOnlyACompleteCatalogBackedProblem() {
        val problem = "{" +
            "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
            "\"title\":\"Access denied\",\"status\":403," +
            "\"detail\":\"You do not have permission to perform this operation.\"," +
            "\"instance\":\"/api/v1/topology\",\"code\":\"AUTHORIZATION_ERROR\"," +
            "\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
            "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
            "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}"
        val handler = ProblemDownstreamExceptionHandler()
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
                .contentType("application/problem+json").body(problem)
        )

        val response = handler.handle(
            HttpRequest.GET<Any>("/api/v1/health")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"),
            exception
        )

        assertEquals(403, response.status.code)
        assertEquals(problem, response.getBody(String::class.java).orElseThrow())
    }

    @Test
    fun rejectsDownstreamProblemWithMismatchedStatus() {
        val problem = "{" +
            "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
            "\"title\":\"Access denied\",\"status\":500," +
            "\"detail\":\"You do not have permission to perform this operation.\"," +
            "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
            "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
            "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}"
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
                .contentType("application/problem+json").body(problem)
        )

        val response = ProblemDownstreamExceptionHandler().handle(
            HttpRequest.GET<Any>("/api/v1/health")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"),
            exception
        )

        assertEquals(503, response.status.code)
        assertTrue(response.getBody(String::class.java).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    fun rejectsDownstreamProblemWithInvalidViolationMessageKeys() {
        val problem = "{" +
            "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
            "\"title\":\"Access denied\",\"status\":403," +
            "\"detail\":\"You do not have permission to perform this operation.\"," +
            "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
            "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
            "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"," +
            "\"violations\":[{\"field\":\"name\",\"message\":\"invalid\",\"messageKey\":\"Errors.Invalid\"}," +
            "{\"field\":\"name\",\"message\":\"invalid\",\"messageKey\":\"\"}," +
            "{\"field\":\"name\",\"message\":\"invalid\",\"messageKey\":\"${"a".repeat(161)}\"}]}"
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
                .contentType("application/problem+json").body(problem)
        )

        val response = ProblemDownstreamExceptionHandler().handle(
            HttpRequest.GET<Any>("/api/v1/health")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"),
            exception
        )

        assertEquals(503, response.status.code)
        assertTrue(response.getBody(String::class.java).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    fun rejectsGovernedDownstreamProblemWithMismatchedCorrelation() {
        val problem = "{" +
            "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
            "\"title\":\"Access denied\",\"status\":403," +
            "\"detail\":\"You do not have permission to perform this operation.\"," +
            "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
            "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000002\"," +
            "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}"
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
                .contentType("application/problem+json").body(problem)
        )

        val response = ProblemDownstreamExceptionHandler().handle(
            HttpRequest.GET<Any>("/api/v1/health")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"),
            exception
        )

        assertEquals(503, response.status.code)
        assertTrue(response.getBody(String::class.java).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    fun rejectsDownstreamProblemWithOversizedInstance() {
        val problem = "{" +
            "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
            "\"title\":\"Access denied\",\"status\":403," +
            "\"detail\":\"You do not have permission to perform this operation.\"," +
            "\"instance\":\"/${"x".repeat(256)}\"," +
            "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
            "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
            "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}"
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
                .contentType("application/problem+json").body(problem)
        )

        val response = ProblemDownstreamExceptionHandler().handle(
            HttpRequest.GET<Any>("/api/v1/health")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"),
            exception
        )

        assertEquals(503, response.status.code)
        assertTrue(response.getBody(String::class.java).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    fun unexpectedFailuresReturnOnlyTheGovernedProblem() {
        val response = ProblemUnexpectedExceptionHandler().handle(
            HttpRequest.GET<Any>("/api/v1/health"),
            IllegalStateException("password=synthetic-secret")
        )

        val body = response.getBody(String::class.java).orElseThrow()
        assertEquals(500, response.status.code)
        assertTrue(body.contains("UNEXPECTED_INTERNAL_ERROR"))
        assertFalse(body.contains("synthetic-secret"))
    }

    @Test
    fun rejectsUnsupportedApiVersionWithoutCallingBusinessRoutes() {
        val filter = ApiVersionFilter()
        val response = first(filter.doFilter(HttpRequest.GET<Any>("/api/v2/health"), neverCalled()))

        assertEquals(404, response.status.code)
    }

    @Test
    fun rateLimitsAKeyAfterTheConfiguredWindowBudget() {
        val filter = RateLimitFilter(Clock.systemUTC())
        val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .header("Authorization", "Bearer synthetic")
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        for (i in 0 until 120) {
            assertEquals(200, first(filter.doFilter(request, chain)).status.code)
        }
        val limited = first(filter.doFilter(request, chain))
        assertEquals(429, limited.status.code)
        assertNotNull(limited.headers["Retry-After"])
    }

    @Test
    fun unauthenticatedAuthorizationHeadersShareRemoteAddressBucket() {
        val filter = RateLimitFilter(Clock.systemUTC(), 1)
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        for (i in 0 until 120) {
            val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")
                .header("Authorization", "Bearer synthetic-$i")
            assertEquals(200, first(filter.doFilter(request, chain)).status.code)
        }
        val limited = first(
            filter.doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions")
                    .header("Authorization", "Bearer synthetic-overflow"),
                chain
            )
        )
        assertEquals(429, limited.status.code)
    }

    @Test
    fun excludesHealthFromRateLimiting() {
        val filter = RateLimitFilter(Clock.systemUTC())
        val request = HttpRequest.GET<Any>("/api/v1/health")
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        for (i in 0 until 121) {
            assertEquals(200, first(filter.doFilter(request, chain)).status.code)
        }
    }

    @Test
    fun metricsAreExcludedFromRateLimiting() {
        val filter = RateLimitFilter(Clock.systemUTC())
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        for (path in arrayOf("/api/v1/liveness", "/api/v1/readiness", "/api/v1/metrics", "/prometheus")) {
            val request = HttpRequest.GET<Any>(path)
            for (i in 0 until 121) {
                assertEquals(200, first(filter.doFilter(request, chain)).status.code)
            }
        }
    }

    @Test
    fun failsClosedWhenTheTrackedKeyBoundIsFull() {
        val filter = RateLimitFilter(Clock.systemUTC(), 2)
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        assertEquals(
            200,
            first(
                filter.doFilter(
                    HttpRequest.GET<Any>("/api/v1/topology/institutions")
                        .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("first")),
                    chain
                )
            ).status.code
        )
        assertEquals(
            200,
            first(
                filter.doFilter(
                    HttpRequest.GET<Any>("/api/v1/topology/institutions")
                        .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("second")),
                    chain
                )
            ).status.code
        )

        val saturated = first(
            filter.doFilter(
                HttpRequest.GET<Any>("/api/v1/topology/institutions")
                    .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("third")),
                chain
            )
        )

        assertEquals(429, saturated.status.code)
        assertNotNull(saturated.headers["Retry-After"])
    }

    @Test
    fun evictsExpiredWindowsBeforeAdmittingNewKeys() {
        val now = AtomicReference(Instant.EPOCH)
        val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = now.get()
        }
        val filter = RateLimitFilter(clock, 2)
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }

        assertEquals(
            200,
            first(
                filter.doFilter(
                    HttpRequest.GET<Any>("/api/v1/topology/institutions")
                        .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("first")),
                    chain
                )
            ).status.code
        )
        assertEquals(
            200,
            first(
                filter.doFilter(
                    HttpRequest.GET<Any>("/api/v1/topology/institutions")
                        .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("second")),
                    chain
                )
            ).status.code
        )

        now.set(Instant.ofEpochSecond(60))
        assertEquals(
            200,
            first(
                filter.doFilter(
                    HttpRequest.GET<Any>("/api/v1/topology/institutions").header("Authorization", "Bearer third"),
                    chain
                )
            ).status.code
        )
    }

    companion object {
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
