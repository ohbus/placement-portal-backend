package com.subhrodip.placementportal.communication

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal class MailpitAdapterTest {
    @Test
    fun postsMessageToMailpitWithoutExposingResponseData() {
        val requestBody = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/send") { exchange ->
            requestBody.set(String(exchange.requestBody.readAllBytes()))
            exchange.sendResponseHeaders(202, 0)
            exchange.responseBody.close()
        }
        server.start()
        try {
            val adapter = MailpitAdapter(
                URI.create("http://localhost:${server.address.port}/send"),
                "no-reply@example.edu",
                HttpClient.newHttpClient()
            )
            val reference = adapter.send(
                UUID.randomUUID(),
                RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                "Welcome",
                "Synthetic body"
            )
            assertTrue(reference.startsWith("mailpit:"))
            assertTrue(requestBody.get().contains("student@example.edu"))
            assertTrue(requestBody.get().contains("Synthetic body"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun nonSuccessResponseAndUnavailableEndpointFailClosed() {
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/fail") { exchange ->
            exchange.sendResponseHeaders(503, 0)
            exchange.responseBody.close()
        }
        server.start()
        try {
            val adapter = MailpitAdapter(
                URI.create("http://localhost:${server.address.port}/fail"),
                "no-reply@example.edu",
                HttpClient.newHttpClient()
            )
            assertEquals(
                NoticeException.Code.ADAPTER_UNAVAILABLE,
                assertThrows(NoticeException::class.java) {
                    adapter.send(
                        UUID.randomUUID(),
                        RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                        "Welcome",
                        "Synthetic body"
                    )
                }.code()
            )
        } finally {
            server.stop(0)
        }
        val unavailable = MailpitAdapter(
            URI.create("http://localhost:1/unavailable"),
            "no-reply@example.edu",
            HttpClient.newHttpClient()
        )
        assertEquals(
            NoticeException.Code.ADAPTER_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                unavailable.send(
                    UUID.randomUUID(),
                    RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                    "Welcome",
                    "Synthetic body"
                )
            }.code()
        )
        assertThrows(NoticeException::class.java) {
            MailpitAdapter("http://localhost:1/unavailable", "no-reply@example.edu")
                .send(
                    UUID.randomUUID(),
                    RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                    "Welcome",
                    "Synthetic body"
                )
        }
    }

    @Test
    fun escapesControlCharactersAndFailsClosedOnTimeout() {
        val requestBody = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/escape") { exchange ->
            requestBody.set(String(exchange.requestBody.readAllBytes()))
            exchange.sendResponseHeaders(202, 0)
            exchange.responseBody.close()
        }
        server.createContext("/slow") { exchange ->
            Thread.sleep(250)
            exchange.sendResponseHeaders(202, 0)
            exchange.responseBody.close()
        }
        server.start()
        try {
            val fastAdapter = MailpitAdapter(
                URI.create("http://localhost:${server.address.port}/escape"),
                "no-reply@example.edu",
                HttpClient.newHttpClient()
            )
            fastAdapter.send(
                UUID.randomUUID(),
                RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                "Sub\tject\u0001",
                "Line1\nLine2\r\b\u000C\"\\"
            )
            val json = requestBody.get()
            assertTrue(json.contains("Sub\\tject\\u0001"))
            assertTrue(json.contains("Line1\\nLine2\\r\\b\\f\\\"\\\\"))

            val slowAdapter = MailpitAdapter(
                URI.create("http://localhost:${server.address.port}/slow"),
                "no-reply@example.edu",
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(50)).build(),
                Duration.ofMillis(50)
            )
            assertEquals(
                NoticeException.Code.ADAPTER_UNAVAILABLE,
                assertThrows(NoticeException::class.java) {
                    slowAdapter.send(
                        UUID.randomUUID(),
                        RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                        "Welcome",
                        "Body"
                    )
                }.code()
            )
        } finally {
            server.stop(0)
        }
    }
}
