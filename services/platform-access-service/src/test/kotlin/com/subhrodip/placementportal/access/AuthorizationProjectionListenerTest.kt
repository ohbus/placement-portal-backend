package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

internal class AuthorizationProjectionListenerTest {
    @Test
    fun acceptsAndProjectsEachSupportedAuthorizationStream() {
        val listener = listener(false)

        assertDoesNotThrow {
            listener.membershipChanged(
                event(
                    "membership",
                    "{\"principalId\":\"$EVENT_ID\",\"institutionId\":\"$INSTITUTION_ID\",\"roleId\":\"$CORRELATION_ID\",\"active\":true}"
                )
            )
        }
        assertDoesNotThrow {
            listener.roleChanged(
                event(
                    "role",
                    "{\"roleId\":\"$EVENT_ID\",\"name\":\"synthetic-role\",\"active\":true}"
                )
            )
        }
        assertDoesNotThrow {
            listener.permissionChanged(
                event(
                    "permission",
                    "{\"permissionId\":\"$EVENT_ID\",\"capability\":\"topology.read\",\"active\":true}"
                )
            )
        }
    }

    @Test
    fun invalidEventsAreQuarantinedWithoutLeakingPayloadErrors() {
        val listener = listener(false)
        val valid = event(
            "membership",
            "{\"principalId\":\"$EVENT_ID\",\"institutionId\":\"$INSTITUTION_ID\",\"roleId\":\"$CORRELATION_ID\",\"active\":true}"
        )

        assertDoesNotThrow { listener.membershipChanged(null) }
        assertDoesNotThrow { listener.membershipChanged("not-json") }
        assertDoesNotThrow {
            listener.membershipChanged(valid.replace("\"specversion\":\"1.0\"", "\"specversion\":\"2.0\""))
        }
        assertDoesNotThrow {
            listener.membershipChanged(valid.replace("\"data\":{", "\"data\":{\"unknown\":true,"))
        }
        assertDoesNotThrow {
            listener.membershipChanged(
                valid.replace(
                    "\"institutionId\":\"$INSTITUTION_ID",
                    "\"institutionId\":\"00000000-0000-0000-0000-000000000999"
                )
            )
        }
    }

    @Test
    fun databaseFailureDuringQuarantineIsGovernedAsUnavailable() {
        val listener = listener(true)

        val exception = assertThrows(GovernedException::class.java) {
            listener.permissionChanged("not-json")
        }
        assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, exception.definition())
    }

    @Test
    fun replayOfMissingEventIsDeniedAndAudited() {
        val listener = listener(false)
        val admin = Authentication.build(
            "synthetic-admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://synthetic-issuer",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only"
            )
        )

        val exception = assertThrows(GovernedException::class.java) {
            listener.replay(EVENT_ID, admin, "synthetic replay", CORRELATION_ID, TRACEPARENT)
        }
        assertEquals(ErrorCatalog.EVENT_CORRUPT, exception.definition())
    }

    @Test
    fun malformedEnvelopeAndDataAreDurablyQuarantinedBeforeProjection() {
        val mapper = ObjectMapper()
        val valid = mapper.readTree(
            event(
                "membership",
                "{\"principalId\":\"$EVENT_ID\",\"institutionId\":\"$INSTITUTION_ID\",\"roleId\":\"$CORRELATION_ID\",\"active\":true}"
            )
        ) as ObjectNode
        val invalid = ArrayList<String>(listOf("", "null", "[]", "$valid {}"))
        for (field in listOf(
            "specversion", "id", "source", "time", "actorId", "aggregateId",
            "institutionId", "correlationId", "causationId", "type", "subject", "schemaVersion",
            "datacontenttype", "data"
        )) {
            val missing = valid.deepCopy()
            missing.remove(field)
            invalid.add(missing.toString())
            for (value in arrayOf<Any?>(null, 17, "")) {
                val malformed = valid.deepCopy()
                malformed.set<ObjectNode>(field, mapper.valueToTree(value))
                invalid.add(malformed.toString())
            }
        }
        for (field in listOf("principalId", "institutionId", "roleId", "active")) {
            val missing = valid.deepCopy()
            (missing["data"] as ObjectNode).remove(field)
            invalid.add(missing.toString())
            for (value in arrayOf<Any?>(null, 17, "invalid")) {
                val malformed = valid.deepCopy()
                (malformed["data"] as ObjectNode).set<ObjectNode>(field, mapper.valueToTree(value))
                invalid.add(malformed.toString())
            }
        }
        invalid.add(valid.deepCopy().put("time", "2026-02-31T00:00:00Z").toString())
        invalid.add(valid.deepCopy().put("traceparent", "malformed").toString())
        invalid.add(valid.deepCopy().put("traceparent", 17).toString())
        for (payload in invalid) {
            val statements = ArrayList<String>()
            val database = recordingDataSource(statements)
            val listener = AuthorizationProjectionListener(
                database,
                mapper,
                AuthorizationService(database, "synthetic-test-only")
            )
            listener.membershipChanged(payload)
            assertEquals(1, statements.size, payload)
            assertTrue(statements.first().contains("insert into authorization_event_quarantine"), payload)
        }
    }

    @Test
    fun acceptsValidProjectionWithoutOptionalTraceparent() {
        val mapper = ObjectMapper()
        val envelope = mapper.readTree(
            event("role", "{\"roleId\":\"$EVENT_ID\",\"name\":\"synthetic-role\",\"active\":false}")
        ) as ObjectNode
        envelope.remove("traceparent")
        val statements = ArrayList<String>()
        val database = recordingDataSource(statements)
        val listener = AuthorizationProjectionListener(
            database,
            mapper,
            AuthorizationService(database, "synthetic-test-only")
        )

        listener.roleChanged(envelope.toString())

        assertTrue(statements.any { it.contains("insert into roles") })
        assertTrue(statements.any { it.contains("insert into authorization_projection_watermarks") })
        assertTrue(statements.none { it.contains("authorization_event_quarantine") })
    }

    companion object {
        private val EVENT_ID = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val INSTITUTION_ID = UUID.fromString("00000000-0000-0000-0000-000000000102")
        private val CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000103")
        private const val TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"

        private fun recordingDataSource(statements: MutableList<String>): DataSource {
            return Proxy.newProxyInstance(
                AuthorizationProjectionListenerTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name != "getConnection") return@newProxyInstance defaultValue(method.returnType)
                Proxy.newProxyInstance(
                    AuthorizationProjectionListenerTest::class.java.classLoader,
                    arrayOf(Connection::class.java)
                ) { _, operation, parameters ->
                    if (operation.name == "prepareStatement") {
                        val sql = parameters[0] as String
                        statements.add(sql)
                        statement(sql)
                    } else {
                        defaultValue(operation.returnType)
                    }
                }
            } as DataSource
        }

        private fun listener(failing: Boolean): AuthorizationProjectionListener {
            val dataSource = if (failing) failingDataSource() else dataSource()
            val authorizationService = AuthorizationService(dataSource, "synthetic-test-only")
            return AuthorizationProjectionListener(dataSource, ObjectMapper(), authorizationService)
        }

        private fun event(kind: String, data: String): String {
            return "{\"specversion\":\"1.0\",\"id\":\"$EVENT_ID\"," +
                "\"type\":\"identity.$kind.changed\",\"source\":\"synthetic.identity\"," +
                "\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"$kind\"," +
                "\"schemaVersion\":\"v1\",\"aggregateId\":\"$EVENT_ID\"," +
                "\"institutionId\":\"$INSTITUTION_ID\",\"actorId\":\"synthetic-actor\"," +
                "\"correlationId\":\"$CORRELATION_ID\",\"causationId\":\"$CORRELATION_ID\"," +
                "\"datacontenttype\":\"application/json\",\"traceparent\":\"$TRACEPARENT\"," +
                "\"data\":$data}"
        }

        private fun dataSource(): DataSource {
            return Proxy.newProxyInstance(
                AuthorizationProjectionListenerTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") connection() else defaultValue(method.returnType)
            } as DataSource
        }

        private fun failingDataSource(): DataSource {
            return Proxy.newProxyInstance(
                AuthorizationProjectionListenerTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") throw SQLException("synthetic outage")
                defaultValue(method.returnType)
            } as DataSource
        }

        private fun connection(): Connection {
            return Proxy.newProxyInstance(
                AuthorizationProjectionListenerTest::class.java.classLoader,
                arrayOf(Connection::class.java)
            ) { _, method, args ->
                if (method.name == "prepareStatement") statement(args[0] as String)
                else defaultValue(method.returnType)
            } as Connection
        }

        private fun statement(sql: String): PreparedStatement {
            return Proxy.newProxyInstance(
                AuthorizationProjectionListenerTest::class.java.classLoader,
                arrayOf(PreparedStatement::class.java)
            ) { _, method, _ ->
                when (method.name) {
                    "executeUpdate" -> 1
                    "executeQuery" -> resultSet(sql)
                    else -> defaultValue(method.returnType)
                }
            } as PreparedStatement
        }

        private fun resultSet(@Suppress("UNUSED_PARAMETER") sql: String): ResultSet {
            return Proxy.newProxyInstance(
                AuthorizationProjectionListenerTest::class.java.classLoader,
                arrayOf(ResultSet::class.java)
            ) { _, method, _ ->
                if (method.name == "next") false else defaultValue(method.returnType)
            } as ResultSet
        }

        private fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Char::class.javaPrimitiveType -> '\u0000'
                Byte::class.javaPrimitiveType -> 0.toByte()
                Short::class.javaPrimitiveType -> 0.toShort()
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0F
                Double::class.javaPrimitiveType -> 0.0
                else -> null
            }
        }
    }
}
