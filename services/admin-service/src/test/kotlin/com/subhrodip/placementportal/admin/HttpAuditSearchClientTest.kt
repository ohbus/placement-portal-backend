package com.subhrodip.placementportal.admin

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.nio.charset.StandardCharsets
import java.util.UUID

internal class HttpAuditSearchClientTest {
    @Test
    fun forwardsScopeCredentialsAndParsesBoundedResults() {
        val server = HttpServer.create(InetSocketAddress(0), 0)
        try {
            server.createContext("/api/v1/audit/admin/events") { exchange ->
                assertEquals("Bearer token", exchange.requestHeaders.getFirst("Authorization"))
                assertEquals("review", exchange.requestHeaders.getFirst("X-Access-Reason"))
                if (exchange.requestURI.query.contains("limit=9")) {
                    exchange.sendResponseHeaders(503, 0)
                    exchange.close()
                    return@createContext
                }
                if (exchange.requestURI.query.contains("limit=8")) {
                    val invalid = "not-json".toByteArray(StandardCharsets.UTF_8)
                    exchange.sendResponseHeaders(200, invalid.size.toLong())
                    exchange.responseBody.write(invalid)
                    exchange.close()
                    return@createContext
                }
                if (exchange.requestURI.query.contains("limit=7")) {
                    val invalidItems = """{"scope":"GLOBAL_PROVIDER","items":"not-a-list"}""".toByteArray(StandardCharsets.UTF_8)
                    exchange.sendResponseHeaders(200, invalidItems.size.toLong())
                    exchange.responseBody.write(invalidItems)
                    exchange.close()
                    return@createContext
                }
                if (exchange.requestURI.query.contains("limit=6")) {
                    val nullBody = "null".toByteArray(StandardCharsets.UTF_8)
                    exchange.sendResponseHeaders(200, nullBody.size.toLong())
                    exchange.responseBody.write(nullBody)
                    exchange.close()
                    return@createContext
                }
                val body = """{"scope":"INSTITUTION","items":[{"action":"registration"}],"nextCursor":""}"""
                    .toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.write(body)
                exchange.close()
            }
            server.start()
            val client = HttpAuditSearchClient(
                URI.create("http://localhost:${server.address.port}"),
                ObjectMapper(),
                HttpClient.newHttpClient(),
            )
            val response = client.search(
                "Bearer token",
                "review",
                UUID.randomUUID().toString(),
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                10,
                "INSTITUTION",
                UUID.randomUUID(),
                "registration",
                "operator",
                UUID.randomUUID(),
                "SUCCESS",
                UUID.randomUUID(),
                "cursor-1",
            )
            assertEquals("INSTITUTION", response["scope"])
            assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
                client.search("Bearer token", "review", null, null, null, 9, "GLOBAL_PROVIDER", null, "", null, null, null, null, null)
            }
            assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
                client.search("Bearer token", "review", null, null, null, 8, "GLOBAL_PROVIDER", null, null, null, null, null, null, null)
            }
            assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
                client.search("Bearer token", "review", null, null, null, 7, "GLOBAL_PROVIDER", null, null, null, null, null, null, null)
            }
            assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
                client.search("Bearer token", "review", null, null, null, 6, "GLOBAL_PROVIDER", null, null, null, null, null, null, null)
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun failsClosedForMissingCredentialsAndBadDependency() {
        val client = HttpAuditSearchClient(
            URI.create("http://127.0.0.1:1"),
            ObjectMapper(),
            HttpClient.newHttpClient(),
        )
        assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
            client.search(null, null, null, "from", "to", 10, "GLOBAL_PROVIDER", null, null, null, null, null, null, null)
        }
        assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
            client.search("Basic token", "review", null, "from", "to", 10, "GLOBAL_PROVIDER", null, null, null, null, null, null, null)
        }
        assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
            client.search("Bearer token", " ", null, "from", "to", 10, "GLOBAL_PROVIDER", null, null, null, null, null, null, null)
        }
        assertThrows(HttpAuditSearchClient.AuditSearchUnavailable::class.java) {
            client.search("Bearer token", "review", null, "from", "to", 10, "GLOBAL_PROVIDER", null, null, null, null, null, null, null)
        }
    }
}
