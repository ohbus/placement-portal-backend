package com.subhrodip.placementportal.communication

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Replaces
import io.micronaut.data.connection.ConnectionOperations
import io.micronaut.data.connection.ConnectionStatus
import io.micronaut.http.HttpStatus
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Named
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.function.Function

@MicronautTest(transactional = false)
@Property(name = "flyway.datasources.default.enabled", value = "false")
@Property(name = "datasources.default.enabled", value = "false")
@Property(
    name = "micronaut.security.token.jwt.signatures.secret.generator.secret",
    value = "synthetic-test-secret-key-with-at-least-32-bytes"
)
internal class NoticeControllerHttpTest {
    @Inject
    lateinit var server: EmbeddedServer

    @Inject
    lateinit var tokenGenerator: JwtTokenGenerator

    @MockBean(ConnectionOperations::class)
    fun connectionOperations(): ConnectionOperations<*> {
        val status = Proxy.newProxyInstance(
            ConnectionStatus::class.java.classLoader,
            arrayOf(ConnectionStatus::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "MockConnectionStatus"
                else -> null
            }
        }
        return Proxy.newProxyInstance(
            ConnectionOperations::class.java.classLoader,
            arrayOf(ConnectionOperations::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "MockConnectionOperations"
                "execute", "executeRead", "executeWrite" -> {
                    @Suppress("UNCHECKED_CAST")
                    val typedStatus = status as ConnectionStatus<Any?>
                    @Suppress("UNCHECKED_CAST")
                    val callback = args?.lastOrNull() as Function<ConnectionStatus<Any?>, Any?>
                    callback.apply(typedStatus)
                }
                "managesConnection" -> false
                else -> null
            }
        } as ConnectionOperations<*>
    }

    @MockBean(NoticeRepository::class)
    @Replaces(JdbcNoticeRepository::class)
    fun noticeRepository(): NoticeRepository = InMemoryNoticeRepository()

    @MockBean(MailpitAdapter::class)
    @Named("mailpit")
    fun mailpitAdapter(): DeliveryAdapter = RecordingAdapter(0)

    @MockBean(LocalSmsAdapter::class)
    @Named("local-sms")
    fun smsAdapter(): DeliveryAdapter = RecordingAdapter(0)

    @Test
    fun enforcesSecuritySerdeAndProblemJsonOverHttp() {
        val client = HttpClient.newHttpClient()
        val institution = UUID.randomUUID()
        val correlation = UUID.randomUUID()
        val baseUrl = "http://127.0.0.1:${server.port}/api/v1/notices"
        val payload = """
            {
              "institutionId": "$institution",
              "templateName": "welcome",
              "templateVersion": 1,
              "audience": "students",
              "subject": "Welcome",
              "body": "Synthetic body",
              "recipients": [
                {
                  "subjectReference": "student-1",
                  "channel": "EMAIL",
                  "destination": "student@example.edu"
                }
              ]
            }
        """.trimIndent()

        val unauthenticated = client.send(
            HttpRequest.newBuilder(URI.create(baseUrl))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(HttpStatus.UNAUTHORIZED.code, unauthenticated.statusCode())

        val token = tokenGenerator.generateToken(
            Authentication.build(
                "operator",
                listOf("ROLE_OPERATOR"),
                mapOf("institution_id" to institution.toString())
            ),
            300
        ).orElseThrow()

        val created = client.send(
            HttpRequest.newBuilder(URI.create(baseUrl))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "http-key-1")
                .header("X-Correlation-Id", correlation.toString())
                .header("X-Access-Reason", "http-test")
                .header("X-MFA-Assurance", "MFA_RECENT")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(HttpStatus.CREATED.code, created.statusCode())
        assertTrue(created.body().contains("\"state\":\"SENT\""))

        val badCorrelation = client.send(
            HttpRequest.newBuilder(URI.create(baseUrl))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "http-key-bad-corr")
                .header("X-Correlation-Id", "not-a-uuid")
                .header("X-Access-Reason", "http-test")
                .header("X-MFA-Assurance", "MFA_RECENT")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY.code, badCorrelation.statusCode())
        assertTrue(badCorrelation.headers().firstValue("Content-Type").orElse("").contains("application/problem+json"))
        assertTrue(badCorrelation.body().contains("\"title\":\"INVALID_REQUEST\""))
    }
}
