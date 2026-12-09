package com.subhrodip.placementportal.health

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class HealthcheckTest {
    @Test
    fun `returns zero for HTTP 200`() {
        withServer(200) { port ->
            assertEquals(0, Healthcheck.probe(defaultPort = port))
        }
    }

    @Test
    fun `returns one for non-200 response`() {
        withServer(503) { port ->
            assertEquals(1, Healthcheck.probe(defaultPort = port))
        }
    }

    @Test
    fun `returns one when connection is refused`() {
        val unusedPort = ServerSocket(0).use { it.localPort }
        assertEquals(1, Healthcheck.probe(defaultPort = unusedPort))
    }

    @Test
    fun `returns one when response times out`() {
        withServer(200, delayMillis = 3_500) { port ->
            assertEquals(1, Healthcheck.probe(defaultPort = port))
        }
    }

    @Test
    fun `returns one for missing and invalid ports`() {
        assertEquals(1, Healthcheck.probe())
        assertEquals(1, Healthcheck.probe(args = arrayOf("0")))
        assertEquals(1, Healthcheck.probe(args = arrayOf("65536")))
        assertEquals(1, Healthcheck.probe(args = arrayOf("invalid")))
    }

    @Test
    fun `CLI argument overrides all fallbacks`() {
        assertEquals(
            8080,
            Healthcheck.resolvePort(
                cliPort = "8080",
                micronautPort = "8081",
                environmentPort = "8082",
                defaultPort = 8083,
            ),
        )
    }

    @Test
    fun `Micronaut environment port precedes PORT and default`() {
        assertEquals(
            8081,
            Healthcheck.resolvePort(
                cliPort = null,
                micronautPort = "8081",
                environmentPort = "8082",
                defaultPort = 8083,
            ),
        )
    }

    @Test
    fun `PORT environment fallback precedes default`() {
        assertEquals(
            8082,
            Healthcheck.resolvePort(
                cliPort = null,
                micronautPort = null,
                environmentPort = "8082",
                defaultPort = 8083,
            ),
        )
    }

    @Test
    fun `default port is final fallback`() {
        assertEquals(
            8083,
            Healthcheck.resolvePort(
                cliPort = null,
                micronautPort = null,
                environmentPort = null,
                defaultPort = 8083,
            ),
        )
    }

    @Test
    fun `port resolution rejects absent and malformed values`() {
        assertThrows(IllegalArgumentException::class.java) {
            Healthcheck.resolvePort(null, null, null, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Healthcheck.resolvePort(null, "bad", null, null)
        }
    }

    private fun withServer(
        status: Int,
        delayMillis: Long = 0,
        assertion: (Int) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newSingleThreadExecutor()
        server.executor = executor
        server.createContext("/api/v1/health") { exchange ->
            respond(exchange, status, delayMillis)
        }
        server.start()
        try {
            assertion(server.address.port)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun respond(exchange: HttpExchange, status: Int, delayMillis: Long) {
        try {
            if (delayMillis > 0) {
                Thread.sleep(delayMillis)
            }
            exchange.sendResponseHeaders(status, -1)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            exchange.close()
        }
    }
}
