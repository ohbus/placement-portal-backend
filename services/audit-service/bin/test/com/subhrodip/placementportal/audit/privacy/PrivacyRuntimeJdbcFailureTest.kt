package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

internal class PrivacyRuntimeJdbcFailureTest {
    private val service = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "keycloak")

    @Test
    fun idempotencyInsertCollisionReturnsOnlyMatchingPersistedResponse() {
        val response = UUID.randomUUID()
        val connection = connection(
            SQLException("duplicate", "23505"),
            mapOf("intent_hash" to "hash", "response_id" to response),
        )
        assertEquals(
            response,
            invoke(
                "claimIdempotency",
                connection,
                "operation",
                UUID.randomUUID(),
                "idempotency-key",
                "hash",
                UUID.randomUUID(),
            ),
        )
        val conflict = assertThrows(PrivacyRuntimeException::class.java) {
            invoke(
                "claimIdempotency",
                connection(SQLException("duplicate", "23505"), mapOf("intent_hash" to "different")),
                "operation",
                UUID.randomUUID(),
                "idempotency-key",
                "hash",
                UUID.randomUUID(),
            )
        }
        assertEquals(HttpStatus.CONFLICT, conflict.status())
    }

    @Test
    fun idempotencyInsertFailureDoesNotInventSuccessfulResponse() {
        for (state in arrayOf("23505", "08006")) {
            val failure = SQLException("insert failed", state)
            assertEquals(
                failure,
                assertThrows(SQLException::class.java) {
                    invoke(
                        "claimIdempotency",
                        connection(failure, emptyMap()),
                        "operation",
                        UUID.randomUUID(),
                        "idempotency-key",
                        "hash",
                        UUID.randomUUID(),
                    )
                },
            )
        }
    }

    @Test
    fun missingRecordsFailClosedAfterConcurrentDeletion() {
        val connection = connection(null, emptyMap())
        for (helper in arrayOf("existingIntentHash", "findVerification")) {
            val exception = assertThrows(PrivacyRuntimeException::class.java) {
                invoke(helper, connection, UUID.randomUUID())
            }
            assertEquals(HttpStatus.NOT_FOUND, exception.status())
        }
        val principal = invoke("principal", Authentication.build("subject", emptyList(), mapOf("iss" to "issuer")))
        val exception = assertThrows(PrivacyRuntimeException::class.java) {
            invoke("findVerificationByChallenge", connection, UUID.randomUUID(), principal, UUID.randomUUID())
        }
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status())
    }

    @Test
    fun requestInsertConflictRejectsMissingOrChangedConcurrentIntent() {
        val institution = UUID.randomUUID()
        val subject = Authentication.build(
            "subject",
            emptyList(),
            mapOf("iss" to "issuer", "institution_id" to institution.toString()),
        )
        for (disappeared in booleanArrayOf(true, false)) {
            val requestReads = AtomicInteger()
            val connection = Proxy.newProxyInstance(
                Connection::class.java.classLoader,
                arrayOf(Connection::class.java),
            ) { _, method, args ->
                if (method.name != "prepareStatement") return@newProxyInstance null
                val sql = args[0].toString()
                Proxy.newProxyInstance(
                    PreparedStatement::class.java.classLoader,
                    arrayOf(PreparedStatement::class.java),
                ) { _, operation, _ ->
                    if (operation.name == "executeUpdate") return@newProxyInstance 0
                    if (operation.name != "executeQuery") return@newProxyInstance null
                    val hasRow = !sql.contains("from privacy_requests where operation") ||
                        (requestReads.getAndIncrement() > 0 && !disappeared)
                    val reads = AtomicInteger()
                    Proxy.newProxyInstance(
                        ResultSet::class.java.classLoader,
                        arrayOf(ResultSet::class.java),
                    ) { _, getter, columns ->
                        when (getter.name) {
                            "next" -> reads.getAndIncrement() == 0 && hasRow
                            "getObject" -> institution
                            "getString" -> "different-intent"
                            "getTimestamp" -> if ("completed_at" == columns[0]) null else Timestamp.from(Instant.now())
                            else -> null
                        }
                    }
                }
            } as Connection
            val source = Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, _, _ -> connection } as DataSource
            val runtime = PrivacyRuntimeService(source, Clock.systemUTC(), "keycloak")
            val exception = assertThrows(PrivacyRuntimeException::class.java) {
                runtime.submit(
                    PrivacyOperations.RequestType.ACCESS,
                    PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                    "concurrent-key",
                    subject,
                    UUID.randomUUID(),
                )
            }
            assertEquals(HttpStatus.CONFLICT, exception.status())
        }
    }

    @Test
    fun requestInsertConflictReturnsMatchingConcurrentIntent() {
        val institution = UUID.randomUUID()
        val requestId = UUID.randomUUID()
        val createdAt = Instant.now()
        val subject = Authentication.build(
            "subject",
            emptyList(),
            mapOf("iss" to "issuer", "institution_id" to institution.toString()),
        )
        val requestReads = AtomicInteger()
        var capturedHash: String? = null
        var rolledBack = false
        val connection = Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, args ->
            if (method.name == "rollback") {
                rolledBack = true
                return@newProxyInstance null
            }
            if (method.name != "prepareStatement") return@newProxyInstance null
            val sql = args[0].toString()
            Proxy.newProxyInstance(
                PreparedStatement::class.java.classLoader,
                arrayOf(PreparedStatement::class.java),
            ) { _, operation, params ->
                if (operation.name == "setString" && sql.contains("insert into privacy_requests") && params[0] == 5) {
                    capturedHash = params[1] as String
                    return@newProxyInstance null
                }
                if (operation.name == "executeUpdate") return@newProxyInstance 0
                if (operation.name != "executeQuery") return@newProxyInstance null
                val hasRow = !sql.contains("from privacy_requests where operation") ||
                    requestReads.getAndIncrement() > 0
                val reads = AtomicInteger()
                Proxy.newProxyInstance(
                    ResultSet::class.java.classLoader,
                    arrayOf(ResultSet::class.java),
                ) { _, getter, columns ->
                    when (getter.name) {
                        "next" -> reads.getAndIncrement() == 0 && hasRow
                        "getObject" -> if (columns[0] == "request_id") requestId else institution
                        "getString" -> when (columns[0]) {
                            1 -> capturedHash
                            "idempotency_key" -> "concurrent-key"
                            "type" -> "ACCESS"
                            "subject_ref" -> "subject"
                            "verification" -> "SUBJECT_VERIFIED"
                            "status" -> "PENDING_APPROVAL"
                            else -> null
                        }
                        "getTimestamp" -> if ("completed_at" == columns[0]) null else Timestamp.from(createdAt)
                        else -> null
                    }
                }
            }
        } as Connection
        val source = Proxy.newProxyInstance(
            DataSource::class.java.classLoader,
            arrayOf(DataSource::class.java),
        ) { _, _, _ -> connection } as DataSource
        val runtime = PrivacyRuntimeService(source, Clock.systemUTC(), "keycloak")
        val result = runtime.submit(
            PrivacyOperations.RequestType.ACCESS,
            PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
            "concurrent-key",
            subject,
            UUID.randomUUID(),
        )
        assertTrue(rolledBack)
        assertEquals(requestId, result.requestId)
        assertEquals("concurrent-key", result.idempotencyKey)
    }

    private fun invoke(name: String, vararg args: Any?): Any? {
        for (method in PrivacyRuntimeService::class.java.declaredMethods) {
            if (method.name == name) {
                method.isAccessible = true
                try {
                    return method.invoke(service, *args)
                } catch (exception: InvocationTargetException) {
                    throw exception.cause ?: exception
                }
            }
        }
        throw AssertionError(name)
    }

    private companion object {
        private fun dummyDataSource(): DataSource =
            Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, _ ->
                throw UnsupportedOperationException(method.name)
            } as DataSource

        private fun connection(insertFailure: SQLException?, collisionRow: Map<String, Any>): Connection {
            val queries = AtomicInteger()
            return Proxy.newProxyInstance(
                Connection::class.java.classLoader,
                arrayOf(Connection::class.java),
            ) { _, method, _ ->
                if (method.name == "prepareStatement") {
                    Proxy.newProxyInstance(
                        PreparedStatement::class.java.classLoader,
                        arrayOf(PreparedStatement::class.java),
                    ) { _, operation, _ ->
                        if (operation.name == "executeQuery") {
                            val row = if (queries.getAndIncrement() == 0) emptyMap() else collisionRow
                            val next = AtomicInteger()
                            return@newProxyInstance Proxy.newProxyInstance(
                                ResultSet::class.java.classLoader,
                                arrayOf(ResultSet::class.java),
                            ) { _, getter, columns ->
                                when (getter.name) {
                                    "next" -> next.getAndIncrement() == 0 && row.isNotEmpty()
                                    "getString", "getObject" -> row[columns[0]]
                                    else -> null
                                }
                            }
                        }
                        if (operation.name == "executeUpdate") {
                            throw insertFailure ?: SQLException("insert failed")
                        }
                        null
                    }
                } else {
                    null
                }
            } as Connection
        }
    }
}
