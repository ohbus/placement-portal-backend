package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.http.filter.ServerFilterPhase
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

@Singleton
@Filter("/api/v1/**")
class RateLimitFilter internal constructor(
    private val clock: Clock,
    private val maxTrackedKeys: Int
) : HttpServerFilter {
    private val windows = ConcurrentHashMap<String, Window>()

    init {
        require(maxTrackedKeys >= 1) { "maxTrackedKeys must be positive" }
    }

    @Inject
    constructor() : this(Clock.systemUTC(), MAX_TRACKED_KEYS)

    internal constructor(clock: Clock) : this(clock, MAX_TRACKED_KEYS)

    override fun getOrder(): Int = ServerFilterPhase.SECURITY.after()

    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> {
        if (request.path == "/api/v1/health" ||
            request.path == "/api/v1/liveness" ||
            request.path == "/api/v1/readiness" ||
            request.path == "/api/v1/metrics" ||
            request.path == "/prometheus"
        ) {
            return chain.proceed(request)
        }
        val principal = request.getUserPrincipal(Authentication::class.java).orElse(null)?.name
        val key = if (principal.isNullOrBlank()) {
            request.remoteAddress.hostString
        } else {
            digest(principal)
        }
        val now = Instant.now(clock).epochSecond
        val next = updateWindow(key, now)
            ?: return Publishers.just(
                ProblemResponses.of(ErrorCatalog.RATE_LIMIT_EXCEEDED, correlationId(request))
                    .header("Retry-After", WINDOW_SECONDS.toString())
            )
        if (next.count > MAX_REQUESTS) {
            return Publishers.just(
                ProblemResponses.of(ErrorCatalog.RATE_LIMIT_EXCEEDED, correlationId(request))
                    .header("Retry-After", (WINDOW_SECONDS - (now - next.startedAt)).toString())
            )
        }
        return chain.proceed(request)
    }

    private fun updateWindow(key: String, now: Long): Window? {
        val current = windows[key]
        if (current != null) {
            val updated = windows.computeIfPresent(key) { _, existing ->
                if (now - existing.startedAt >= WINDOW_SECONDS) {
                    Window(now, 1)
                } else {
                    Window(existing.startedAt, existing.count + 1)
                }
            }
            if (updated != null) {
                return updated
            }
        }
        synchronized(windows) {
            val rechecked = windows[key]
            if (rechecked != null) {
                val next = if (now - rechecked.startedAt >= WINDOW_SECONDS) {
                    Window(now, 1)
                } else {
                    Window(rechecked.startedAt, rechecked.count + 1)
                }
                windows[key] = next
                return next
            }

            windows.entries.removeIf { entry -> now - entry.value.startedAt >= WINDOW_SECONDS }
            if (windows.size >= maxTrackedKeys) {
                return null
            }
            val next = Window(now, 1)
            windows[key] = next
            return next
        }
    }

    private data class Window(val startedAt: Long, val count: Int)

    companion object {
        private const val MAX_REQUESTS = 120
        private const val WINDOW_SECONDS = 60L
        private const val MAX_TRACKED_KEYS = 10_000

        private fun correlationId(request: HttpRequest<*>): String? = request.headers["X-Correlation-Id"]

        private fun digest(value: String): String {
            return try {
                val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
                val result = StringBuilder(bytes.size * 2)
                for (item in bytes) {
                    result.append("%02x".format(item))
                }
                result.toString()
            } catch (e: NoSuchAlgorithmException) {
                throw GovernedException(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR, e)
            }
        }
    }
}
