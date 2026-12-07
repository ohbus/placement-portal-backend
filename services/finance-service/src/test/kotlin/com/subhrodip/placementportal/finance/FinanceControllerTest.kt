package com.subhrodip.placementportal.finance

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.token.validator.TokenValidator
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.inject.Singleton
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.reactivestreams.Publisher
import org.testcontainers.containers.PostgreSQLContainer
import java.lang.reflect.Method
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JdkHttpRequest
import java.net.http.HttpResponse as JdkHttpResponse
import java.util.UUID
import java.util.function.Supplier
import javax.sql.DataSource

class FinanceControllerTest {
    private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
    private val DEMAND = UUID.fromString("00000000-0000-0000-0000-000000000201")
    private val controller = FinanceController(FinanceService(PGSimpleDataSource(), FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), SimpleMeterRegistry()))

    @Test
    fun malformedCommandsReturnProblemResponses() {
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.feeStructure(operator(), "fee-key-1", null).status)
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.demand(operator(), command = null).status)
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.eligibility(operator(), command = null).status)
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.instalment(operator(), command = null).status)
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.payment(operator(), "payment-key-1", command = null).status)
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.callback(operator(), "callback-key-1", command = null).status)
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.receipt(operator(), "receipt-key-1", command = null).status)
    }

    @Test
    fun correlationHeaderValidationAndDirectEndpointsWork() {
        val actor = Authentication.build("subject",
            listOf("finance.operator", "finance.callback", "student"),
            mapOf("iss" to "https://issuer.test", "sub" to "subject", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "authenticator-backed", "student_id" to DEMAND.toString()))
        val foreignInstitution = UUID.fromString("00000000-0000-0000-0000-000000000999")
        val amount = BigDecimal("10.00")
        val traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        val validCorrelation = UUID.randomUUID().toString()

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.payment(actor, "corr-key-1", "not-a-uuid", traceparent,
            PaymentCommand(foreignInstitution, DEMAND, amount, "SUCCESS", "local-provider", "pay")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.payment(actor, "corr-key-2", validCorrelation, traceparent,
            PaymentCommand(foreignInstitution, DEMAND, amount, "SUCCESS", "local-provider", "pay")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.callback(actor, "corr-key-3", validCorrelation, traceparent,
            CallbackCommand(foreignInstitution, DEMAND, amount, "local-provider", "SUCCESS", "callback")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.receipt(actor, "corr-key-4", validCorrelation, traceparent,
            ReceiptCommand(foreignInstitution, DEMAND, amount, "receipt")).status)
    }

    @Test
    fun validCommandsWithoutIdentityAreForbidden() {
        val demand = DemandCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(),
                BigDecimal("20.00"), BigDecimal.ZERO, "2026-09-01", "reason")
        val payment = PaymentCommand(INSTITUTION, DEMAND, BigDecimal("10.00"), "SUCCESS",
                "provider", "reason")
        val callback = CallbackCommand(INSTITUTION, DEMAND, BigDecimal("10.00"), "provider",
                "SUCCESS", "reason")
        assertEquals(HttpStatus.FORBIDDEN, controller.demand(null, "demand-key-2", demand).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.payment(null, "payment-key-2", command = payment).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.callback(null, "callback-key-2", command = callback).status)
    }

    @Test
    fun crossInstitutionCommandsAreForbiddenBeforeStorageAccess() {
        val foreignInstitution = UUID.fromString("00000000-0000-0000-0000-000000000999")
        val actor = Authentication.build("subject",
                listOf("finance.operator", "finance.callback", "student"),
                mapOf("iss" to "https://issuer.test", "sub" to "subject", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "authenticator-backed", "payment_adapter" to "local", "student_id" to DEMAND.toString()))
        val authorization = FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed")
        assertDoesNotThrow({ authorization.requireOperator(actor, INSTITUTION, "approved") })
        assertDoesNotThrow({ authorization.requireCallback(actor, INSTITUTION) })
        assertDoesNotThrow({ authorization.requireStudentOwner(actor, INSTITUTION, DEMAND) })
        val amount = BigDecimal("10.00")
        val key = "cross-institution-key"
        assertEquals(HttpStatus.FORBIDDEN, controller.feeStructure(actor, key,
                FeeStructureCommand(foreignInstitution, DEMAND, "Synthetic fee", amount, "setup")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.demand(actor, key,
                DemandCommand(foreignInstitution, DEMAND, DEMAND, amount, BigDecimal.ZERO,
                        "2026-09-01", "demand")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.instalment(actor, key,
                InstalmentCommand(foreignInstitution, DEMAND, amount, "2026-09-01", "schedule")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.payment(actor, key,
                command = PaymentCommand(foreignInstitution, DEMAND, amount, "SUCCESS", "local-provider", "pay")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.callback(actor, key,
                command = CallbackCommand(foreignInstitution, DEMAND, amount, "local-provider", "SUCCESS", "callback")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.receipt(actor, key,
                command = ReceiptCommand(foreignInstitution, DEMAND, amount, "receipt")).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.replay(actor, DEMAND,
                FinanceController.ReplayCommand(foreignInstitution, "recovery")).status)
    }

    @Test
    fun mapsEveryFinanceFailureToProblemStatus() {
        val execute = FinanceController::class.java.getDeclaredMethod("execute", Supplier::class.java, HttpStatus::class.java)
        execute.setAccessible(true)
        assertEquals(HttpStatus.FORBIDDEN, status(execute, FinanceError.FORBIDDEN))
        assertEquals(HttpStatus.NOT_FOUND, status(execute, FinanceError.NOT_FOUND))
        assertEquals(HttpStatus.CONFLICT, status(execute, FinanceError.IDEMPOTENCY_CONFLICT))
        assertEquals(HttpStatus.CONFLICT, status(execute, FinanceError.CALLBACK_CONFLICT))
        assertEquals(HttpStatus.CONFLICT, status(execute, FinanceError.QUARANTINED))
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(execute, FinanceError.PAYMENT_FAILED))
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, status(execute, FinanceError.STORAGE_UNAVAILABLE))
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(execute, FinanceError.INVALID_REQUEST))
    }

    @Test
    fun httpEndpointsEnforceSecuredMissingIdempotencyKeyAndJsonRoundTrip() {
        PostgreSQLContainer<Nothing>("postgres:16-alpine").use { postgres ->
            postgres.start()
            val properties = mapOf(
                "micronaut.server.port" to -1,
                "datasources.default.url" to postgres.jdbcUrl,
                "datasources.default.username" to postgres.username,
                "datasources.default.password" to postgres.password,
                "micronaut.security.token.jwt.enabled" to false,
                "finance.test.auth-enabled" to true,
                "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER" to "https://issuer.test",
                "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE" to "finance",
                "MFA_ASSURANCE_SOURCE" to "authenticator-backed",
            )
            ApplicationContext.builder(properties).build().use { context ->
                context.start()
                val server = context.getBean(EmbeddedServer::class.java)
                server.start()
                val client = HttpClient.newHttpClient()
                val baseUri = "http://localhost:${server.port}/api/v1/finance/fee-structures"
                val termId = UUID.randomUUID()
                val body = """{"institutionId":"$INSTITUTION","academicTermId":"$termId","name":"HTTP Tuition","amount":125.50,"reason":"http test"}"""

                val unauthenticated = client.send(
                    JdkHttpRequest.newBuilder(URI.create(baseUri))
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", "http-unauth-key-1")
                        .POST(JdkHttpRequest.BodyPublishers.ofString(body))
                        .build(),
                    JdkHttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(401, unauthenticated.statusCode())

                val missingKey = client.send(
                    JdkHttpRequest.newBuilder(URI.create(baseUri))
                        .header("Authorization", "Bearer valid-test-token")
                        .header("Content-Type", "application/json")
                        .POST(JdkHttpRequest.BodyPublishers.ofString(body))
                        .build(),
                    JdkHttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(422, missingKey.statusCode())
                assertTrue(missingKey.headers().firstValue("Content-Type").orElse("").contains("application/problem+json"))
                assertTrue(missingKey.body().contains("INVALID_REQUEST"))

                val created = client.send(
                    JdkHttpRequest.newBuilder(URI.create(baseUri))
                        .header("Authorization", "Bearer valid-test-token")
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", "http-valid-key-1")
                        .POST(JdkHttpRequest.BodyPublishers.ofString(body))
                        .build(),
                    JdkHttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(201, created.statusCode())
                assertTrue(created.body().contains("\"name\":\"HTTP Tuition\""))
                assertTrue(created.body().contains("\"duplicate\":false"))

                val duplicate = client.send(
                    JdkHttpRequest.newBuilder(URI.create(baseUri))
                        .header("Authorization", "Bearer valid-test-token")
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", "http-valid-key-1")
                        .POST(JdkHttpRequest.BodyPublishers.ofString(body))
                        .build(),
                    JdkHttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(201, duplicate.statusCode())
                assertTrue(duplicate.body().contains("\"duplicate\":true"))
                assertFalse(duplicate.body().contains("\"duplicate\":false"))

                val eventId = UUID.randomUUID()
                context.getBean(DataSource::class.java).connection.use { connection ->
                    connection.prepareStatement(
                        "insert into finance_outbox(event_id,institution_id,action,status,attempts) values (?,?,?,'DLQ',3)",
                    ).use { statement ->
                        statement.setObject(1, eventId)
                        statement.setObject(2, INSTITUTION)
                        statement.setString(3, "PAYMENT_SUCCEEDED")
                        statement.executeUpdate()
                    }
                }
                val replayUri = "http://localhost:${server.port}/api/v1/finance/outbox/$eventId/replay"
                val replayBody = """{"institutionId":"$INSTITUTION","reason":"http replay"}"""
                val replayed = client.send(
                    JdkHttpRequest.newBuilder(URI.create(replayUri))
                        .header("Authorization", "Bearer valid-test-token")
                        .header("Content-Type", "application/json")
                        .POST(JdkHttpRequest.BodyPublishers.ofString(replayBody))
                        .build(),
                    JdkHttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, replayed.statusCode())
                assertTrue(replayed.body().contains("\"status\":\"PENDING\""))

                val replayAgain = client.send(
                    JdkHttpRequest.newBuilder(URI.create(replayUri))
                        .header("Authorization", "Bearer valid-test-token")
                        .header("Content-Type", "application/json")
                        .POST(JdkHttpRequest.BodyPublishers.ofString(replayBody))
                        .build(),
                    JdkHttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(404, replayAgain.statusCode())
            }
        }
    }

    private fun status(execute: Method, error: FinanceError): HttpStatus {
        val response = (execute.invoke(null,
                Supplier<Any> { throw FinanceException(error) }, HttpStatus.OK) as HttpResponse<*>)
        return response.status
    }

    private fun operator(): Authentication {
        return Authentication.build("operator", mapOf("institution_id" to INSTITUTION.toString(), "mfa_assurance" to "RECENT"))
    }
}

@Singleton
@Requires(property = "finance.test.auth-enabled", value = "true")
class TestFinanceTokenValidator : TokenValidator<HttpRequest<*>> {
    override fun validateToken(token: String, request: HttpRequest<*>?): Publisher<Authentication> {
        if (token != "valid-test-token") return Publishers.empty()
        val institutionId = UUID.fromString("00000000-0000-0000-0000-000000000101")
        return Publishers.just(
            Authentication.build(
                "http-operator",
                listOf("finance.operator"),
                mapOf(
                    "iss" to "https://issuer.test",
                    "sub" to "http-operator",
                    "aud" to "finance",
                    "institution_id" to institutionId.toString(),
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to "authenticator-backed",
                ),
            ),
        )
    }
}
