package com.subhrodip.placementportal.document

import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Replaces
import io.micronaut.http.HttpStatus
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Base64
import java.util.UUID

@MicronautTest(transactional = false)
@Property(name = "flyway.datasources.default.enabled", value = "false")
@Property(name = "datasources.default.enabled", value = "false")
@Property(
    name = "micronaut.security.token.jwt.signatures.secret.generator.secret",
    value = "synthetic-test-secret-key-with-at-least-32-bytes"
)
internal class DocumentControllerHttpTest {
    @Inject
    lateinit var server: EmbeddedServer

    @Inject
    lateinit var tokenGenerator: JwtTokenGenerator

    @Inject
    lateinit var database: JdbcStub

    @Factory
    class TestBeans {
        @Singleton
        fun jdbcStub(): JdbcStub = JdbcStub()

        @Singleton
        @Replaces(DocumentService::class)
        fun documentService(database: JdbcStub): DocumentService = DocumentService(
            database.dataSource(),
            DocumentServiceTest.RecordingStore(),
            object : VirusScanner {
                override fun scan(content: ByteArray): ScanResult = ScanResult.CLEAN
            }
        )
    }

    @Test
    fun enforcesSecurityHeadersAndSerdeOverHttp() {
        val client = HttpClient.newHttpClient()
        val institution = UUID.randomUUID()
        val content = "synthetic-pdf-bytes".toByteArray()
        val checksum = DocumentValidator.sha256(content)
        val encodedContent = Base64.getEncoder().encodeToString(content)
        val baseUrl = "http://127.0.0.1:${server.port}/api/v1/documents"
        val payload = """
            {
              "institutionId": "$institution",
              "ownerReference": "student-1",
              "filename": "proof.pdf",
              "contentType": "application/pdf",
              "checksumSha256": "$checksum",
              "content": "$encodedContent"
            }
        """.trimIndent()

        val unauthenticated = client.send(
            HttpRequest.newBuilder(URI.create(baseUrl))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "http-doc-key-0")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(HttpStatus.UNAUTHORIZED.code, unauthenticated.statusCode())

        val token = tokenGenerator.generateToken(
            Authentication.build(
                "student-1",
                listOf("ROLE_STUDENT"),
                mapOf("institution_id" to institution.toString())
            ),
            300
        ).orElseThrow()

        val created = client.send(
            HttpRequest.newBuilder(URI.create(baseUrl))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "http-doc-key-1")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(HttpStatus.CREATED.code, created.statusCode())
        assertTrue(created.body().contains("\"state\":\"AVAILABLE\""))

        val documentId = database.rows.keys.first()
        val download = client.send(
            HttpRequest.newBuilder(URI.create("$baseUrl/$documentId/download"))
                .header("Authorization", "Bearer $token")
                .header("X-Institution-Id", institution.toString())
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(HttpStatus.OK.code, download.statusCode())
        assertTrue(download.body().contains("\"url\""))

        val wrongTenant = client.send(
            HttpRequest.newBuilder(URI.create("$baseUrl/$documentId/download"))
                .header("Authorization", "Bearer $token")
                .header("X-Institution-Id", UUID.randomUUID().toString())
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(HttpStatus.FORBIDDEN.code, wrongTenant.statusCode())
        assertTrue(wrongTenant.body().contains("\"title\":\"FORBIDDEN\""))
    }
}
