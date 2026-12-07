package com.subhrodip.placementportal.document

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal class S3ObjectStoreTest {
    @Test
    fun storesDeletesAndPresignsPrivateObjects() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            exchange.requestBody.readAllBytes()
            exchange.sendResponseHeaders(if (exchange.requestMethod == "DELETE") 204 else 200, -1)
            exchange.close()
        }
        server.start()
        try {
            val store = S3ObjectStore(
                "http://127.0.0.1:${server.address.port}",
                "us-east-1", "minioadmin", "example-only-change-me", "private-documents"
            )
            store.put("institution/document", "bytes".toByteArray(), "application/pdf")
            store.delete("institution/document")
            val capability = store.issueDownload(UUID.randomUUID(), "institution/document", Duration.ofSeconds(30))
            store.close()

            assertEquals(2, requests.get())
            val presignedUri = URI.create(capability.url())
            assertEquals("127.0.0.1", presignedUri.host)
            assertTrue(presignedUri.path.startsWith("/private-documents/institution/document"))
            assertTrue(
                capability.url().contains("institution%2Fdocument") ||
                    capability.url().contains("institution/document")
            )
            assertTrue(capability.expiresAt().isAfter(Instant.now()))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun deleteFailureThrowsStorageUnavailable() {
        val store = S3ObjectStore(
            "http://127.0.0.1:1",
            "us-east-1", "minioadmin", "example-only-change-me", "private-documents"
        )
        try {
            assertEquals(
                DocumentException.Code.STORAGE_UNAVAILABLE,
                assertThrows(DocumentException::class.java) {
                    store.delete("institution/document")
                }.code()
            )
        } finally {
            store.close()
        }
    }
}
