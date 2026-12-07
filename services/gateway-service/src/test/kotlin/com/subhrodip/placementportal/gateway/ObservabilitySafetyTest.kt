package com.subhrodip.placementportal.gateway

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.LoggingEvent
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpRequestWrapper
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.filter.ServerFilterChain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import org.slf4j.MDC
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class ObservabilitySafetyTest {
    @AfterEach
    fun clearContext() {
        MDC.clear()
    }

    @Test
    fun restoresCallerContextWhenChainThrowsBeforeSubscription() {
        MDC.put("correlation_id", "outer")
        assertThrows(IllegalStateException::class.java) {
            CorrelationFilter().doFilter(
                request(),
                ServerFilterChain {
                    assertEquals(CORRELATION, MDC.get("correlation_id"))
                    throw IllegalStateException("synthetic")
                }
            )
        }
        assertEquals("outer", MDC.get("correlation_id"))
        assertNull(MDC.get("traceparent"))
    }

    @Test
    fun restoresContextForReactiveFailureAndCancellation() {
        for (cancel in booleanArrayOf(false, true)) {
            val observed = AtomicReference<String?>()
            val publisher = CorrelationFilter().doFilter(
                request(),
                ServerFilterChain {
                    Publisher { subscriber ->
                        subscriber.onSubscribe(object : Subscription {
                            override fun request(amount: Long) {
                                observed.set(MDC.get("correlation_id"))
                                subscriber.onError(IllegalStateException("synthetic"))
                            }

                            override fun cancel() {
                                observed.set(MDC.get("correlation_id"))
                            }
                        })
                    }
                }
            )
            assertNull(MDC.get("correlation_id"))
            val subscription = AtomicReference<Subscription>()
            publisher.subscribe(object : Subscriber<MutableHttpResponse<*>> {
                override fun onSubscribe(value: Subscription) {
                    subscription.set(value)
                }

                override fun onNext(response: MutableHttpResponse<*>) {}

                override fun onError(error: Throwable) {
                    assertEquals(CORRELATION, MDC.get("correlation_id"))
                }

                override fun onComplete() {}
            })
            if (cancel) subscription.get().cancel() else subscription.get().request(1)
            assertEquals(CORRELATION, observed.get())
            assertNull(MDC.get("correlation_id"))
        }
    }

    @Test
    fun propagatesResponseContextAcrossThreadsAndRestoresWorkerContext() {
        MDC.put("outer", "preserved")
        val finished = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val publisher = CorrelationFilter().doFilter(
            request(),
            ServerFilterChain {
                Publisher { subscriber ->
                    subscriber.onSubscribe(object : Subscription {
                        override fun request(amount: Long) {
                            Thread.ofPlatform().start {
                                MDC.put("worker", "preserved")
                                try {
                                    subscriber.onNext(HttpResponse.ok<Any>())
                                    subscriber.onComplete()
                                    assertEquals("preserved", MDC.get("worker"))
                                    assertNull(MDC.get("correlation_id"))
                                } catch (error: Throwable) {
                                    failure.set(error)
                                } finally {
                                    MDC.clear()
                                    finished.countDown()
                                }
                            }
                        }

                        override fun cancel() {}
                    })
                }
            }
        )
        assertNull(MDC.get("correlation_id"))
        publisher.subscribe(object : Subscriber<MutableHttpResponse<*>> {
            override fun onSubscribe(subscription: Subscription) {
                subscription.request(1)
            }

            override fun onNext(response: MutableHttpResponse<*>) {
                assertEquals(CORRELATION, MDC.get("correlation_id"))
                assertEquals("preserved", MDC.get("outer"))
                assertEquals(CORRELATION, response.headers["X-Correlation-Id"])
            }

            override fun onError(error: Throwable) {
                failure.set(error)
            }

            override fun onComplete() {}
        })
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertNull(failure.get())
        assertEquals("preserved", MDC.get("outer"))
        assertNull(MDC.get("correlation_id"))
    }

    @Test
    fun structuredLogEscapesAllJsonControlCharacters() {
        val event = LoggingEvent()
        val message = "synthetic\t\b\u000c\u0000\u001f\n\r\"\\"
        event.message = message
        event.loggerName = "synthetic"
        event.level = Level.INFO
        event.setMDCPropertyMap(emptyMap())
        val json = StructuredJsonLayout().doLayout(event)
        assertEquals(message, ObjectMapper().readTree(json).get("message").textValue())
    }

    @Test
    fun redactsQuotedSecretsIncludingWhitespaceAndEscapedQuotes() {
        val input = "{\"password\":\"synthetic secret with spaces\",\"token\":\"escaped\\\"secret\"," +
            "\"email\":\"synthetic@example.invalid\"} secret='synthetic phrase' Authorization=Bearer synthetic-token"
        val redacted = StructuredJsonLayout.redact(input)
        assertFalse(redacted.contains("synthetic"))
        assertFalse(redacted.contains("escaped"))
        assertTrue(redacted.contains("password=[REDACTED]"))
    }

    companion object {
        private const val CORRELATION = "00000000-0000-0000-0000-000000000010"
        private const val TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"

        private fun request(): HttpRequest<*> {
            val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")
                .header("X-Correlation-Id", CORRELATION)
                .header("traceparent", TRACE)
            return object : HttpRequestWrapper<Any>(request) {
                override fun mutate(): MutableHttpRequest<Any> = request
            }
        }
    }
}
