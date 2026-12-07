package com.subhrodip.placementportal.access

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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

internal class InstitutionServiceBranchTest {
    @Test
    fun rejectsInvalidCommandsAndKeysBeforeOpeningDatabase() {
        val service = service(null, true, true)
        assertError(PlatformError.INVALID_REQUEST) { create(service, null, "synthetic-key") }
        for (name in arrayOf(null, " ", "x".repeat(201))) {
            assertError(PlatformError.INVALID_REQUEST) {
                create(service, InstitutionCommand(name, "UNIVERSITY", null, "support", "MFA_RECENT"), "synthetic-key")
            }
        }
        for (type in arrayOf(null, "OTHER")) {
            assertError(PlatformError.INVALID_REQUEST) {
                create(service, InstitutionCommand("Synthetic", type, null, "support", "MFA_RECENT"), "synthetic-key")
            }
        }
        assertError(PlatformError.MFA_REQUIRED) {
            create(service, InstitutionCommand("Synthetic", "COLLEGE", null, "support", null), "synthetic-key")
        }
        for (key in arrayOf(null, "short", "x".repeat(129))) {
            assertError(PlatformError.IDEMPOTENCY_KEY_INVALID) { create(service, command(null), key) }
        }
    }

    @Test
    fun failsClosedForInsufficientScopeMfaAndMalformedCursor() {
        assertError(PlatformError.TOPOLOGY_SCOPE_DENIED) {
            service(null, false, true).list(ADMIN, 1, null, "support", ID, null)
        }
        assertError(PlatformError.MFA_REQUIRED) {
            service(null, true, false).list(ADMIN, 1, null, "support", ID, null)
        }
        assertError(PlatformError.INVALID_CURSOR) {
            service(null, true, true).list(ADMIN, 1, "invalid", "support", ID, null)
        }
    }

    @Test
    fun paginatesByCursorAndAuditsSuccessfulReads() {
        val database = Database()
        database.rows = listOf(row(ID), row(UUID.fromString("00000000-0000-0000-0000-000000000002")))
        var page = service(database, true, true).list(ADMIN, 1, ID.toString(), "support", ID, null)
        assertTrue(page.hasNext())
        assertEquals(ID.toString(), page.nextCursor())
        assertEquals(1, page.items().size)
        assertTrue(database.sql.any { it.contains("where institution_id > ?") })
        assertTrue(database.sql.any { it.contains("insert into audit_records") })
        database.rows = emptyList()
        page = service(database, true, true).list(ADMIN, 1, " ", "support", ID, null)
        assertFalse(page.hasNext())
        assertNull(page.nextCursor())
    }

    @Test
    fun rejectsMissingInactiveAndNonUniversityAwardingInstitutionsAndRollsBack() {
        for (error in listOf(
            PlatformError.INSTITUTION_NOT_FOUND,
            PlatformError.INSTITUTION_INACTIVE,
            PlatformError.TOPOLOGY_RELATIONSHIP_INVALID
        )) {
            val database = Database()
            database.rows = if (error == PlatformError.INSTITUTION_NOT_FOUND) {
                emptyList()
            } else {
                listOf(mapOf("active" to (error != PlatformError.INSTITUTION_INACTIVE), "type" to "COLLEGE"))
            }
            assertError(error) { create(service(database, true, true), command(ID), "synthetic-key") }
            assertTrue(database.rolledBack)
            assertFalse(database.committed)
            assertFalse(database.sql.any { it.startsWith("insert into institutions") })
        }
    }

    @Test
    fun createsInstitutionWithValidAwardingUniversityAndTrace() {
        val database = Database()
        database.rows = listOf(mapOf("active" to true, "type" to "UNIVERSITY"))
        val service = service(database, true, true)
        val result = create(service, command(ID), "synthetic-key")
        assertFalse(result.duplicate())
        assertEquals(ID, result.institution().awardingInstitutionId())
        assertTrue(database.committed)
        assertFalse(database.rolledBack)
        val event = ObjectMapper().readTree(
            service.eventPayload(ID.toString(), result.institution(), ADMIN, ID, ID, "synthetic-trace")
        )
        assertEquals("synthetic-trace", event["traceparent"].asText())
        assertEquals(ID.toString(), event["data"]["awardingInstitutionId"].asText())
    }

    @Test
    fun recordsDeniedAccessAndMapsAuditFailure() {
        val database = Database()
        service(database, true, true).recordDenied(ADMIN, "topology.institution.create", "support", ID, null)
        assertTrue(database.sql.any { it.startsWith("insert into audit_records") })
        database.failAudit = true
        assertError(PlatformError.DATABASE_UNAVAILABLE) {
            service(database, true, true).recordDenied(ADMIN, "topology.institution.create", "support", ID, null)
        }
        assertError(PlatformError.DATABASE_UNAVAILABLE) {
            service(database, true, true).list(ADMIN, 1, null, "support", ID, null)
        }
        assertError(PlatformError.DATABASE_UNAVAILABLE) {
            create(service(database, true, true), command(null), "synthetic-key")
        }
        assertTrue(database.rolledBack)
    }

    @Test
    fun mapsSerializationFailuresWithoutOpeningDatabase() {
        val brokenMapper = object : ObjectMapper() {
            override fun writeValueAsString(value: Any?): String {
                throw object : JsonProcessingException("synthetic serialization failure") {}
            }
        }
        val service = InstitutionService(AuditJdbcFixture().dataSource(), brokenMapper, authorization(true, true))
        assertError(PlatformError.UNEXPECTED_INTERNAL_ERROR) { create(service, command(null), "synthetic-key") }
        assertError(PlatformError.UNEXPECTED_INTERNAL_ERROR) {
            service.eventPayload(ID.toString(), Institution(ID, "Synthetic", "UNIVERSITY", null, true), ADMIN, ID, ID, null)
        }
    }

    @Test
    fun rollsBackWhenDuplicateRecordDisappearsOrCannotBeDecoded() {
        val missing = Database()
        missing.claimed = false
        assertError(PlatformError.DATABASE_UNAVAILABLE) {
            create(service(missing, true, true), command(null), "synthetic-key")
        }
        assertTrue(missing.rolledBack)
        val corrupt = Database()
        corrupt.claimed = false
        corrupt.rows = listOf(mapOf("result_json" to "invalid"))
        assertError(PlatformError.UNEXPECTED_INTERNAL_ERROR) {
            create(service(corrupt, true, true), command(null), "synthetic-key")
        }
        assertTrue(corrupt.rolledBack)
    }

    private class Database {
        val sql = ArrayList<String>()
        var rows: List<Map<String, Any?>> = emptyList()
        var rolledBack: Boolean = false
        var committed: Boolean = false
        var failAudit: Boolean = false
        var claimed: Boolean = true
        var intentHash: String? = null

        fun source(): DataSource {
            return proxy(DataSource::class.java) { method, _ ->
                if (method == "getConnection") {
                    proxy(Connection::class.java) { operation, values ->
                        when (operation) {
                            "prepareStatement" -> statement(values!![0] as String)
                            "commit" -> {
                                committed = true
                                null
                            }

                            "rollback" -> {
                                rolledBack = true
                                null
                            }

                            "close", "setAutoCommit" -> null
                            else -> throw UnsupportedOperationException(operation)
                        }
                    }
                } else {
                    throw UnsupportedOperationException(method)
                }
            }
        }

        private fun statement(query: String): PreparedStatement {
            sql.add(query)
            if (failAudit && query.startsWith("insert into audit_records")) {
                throw SQLException("synthetic audit unavailable")
            }
            return proxy(PreparedStatement::class.java) { operation, values ->
                if (operation.startsWith("set")) {
                    if (query.startsWith("insert into idempotency_records") && values!![0] == 5) {
                        intentHash = values[1] as String?
                    }
                    return@proxy null
                }
                when (operation) {
                    "executeUpdate" -> if (query.startsWith("insert into idempotency_records") && !claimed) 0 else 1
                    "executeQuery" -> {
                        var index = -1
                        proxy(ResultSet::class.java) { read, fields ->
                            when (read) {
                                "next" -> ++index < rows.size
                                "getString", "getObject", "getBoolean" -> {
                                    if (fields!![0] == "intent_hash") intentHash else rows[index][fields[0]]
                                }

                                "close" -> null
                                else -> throw UnsupportedOperationException(read)
                            }
                        }
                    }

                    "close" -> null
                    else -> throw UnsupportedOperationException(operation)
                }
            }
        }
    }

    private fun interface Invocation {
        fun call(method: String, arguments: Array<Any?>?): Any?
    }

    companion object {
        private val ID = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val ADMIN = Authentication.build("synthetic-subject", emptyList(), mapOf("iss" to "synthetic-issuer"))

        private fun row(id: UUID): Map<String, Any?> =
            mapOf("institution_id" to id, "name" to "Synthetic", "type" to "UNIVERSITY", "active" to true)

        private fun command(awarding: UUID?): InstitutionCommand =
            InstitutionCommand(" Synthetic ", "COLLEGE", awarding, "support", "MFA_RECENT")

        private fun create(
            service: InstitutionService,
            command: InstitutionCommand?,
            key: String?
        ): InstitutionService.CreateResult = service.create(ADMIN, command, key, ID, ID, null)

        private fun assertError(expected: PlatformError, action: () -> Unit) {
            assertEquals(expected, assertThrows(PlatformException::class.java) { action() }.error())
        }

        private fun service(database: Database?, admin: Boolean, mfa: Boolean): InstitutionService {
            val ds = database?.source() ?: AuditJdbcFixture().dataSource()
            return InstitutionService(ds, ObjectMapper(), authorization(admin, mfa))
        }

        private fun authorization(admin: Boolean, mfa: Boolean): AuthorizationService {
            return object : AuthorizationService(AuditJdbcFixture().dataSource(), "synthetic-test-only") {
                override fun principal(authentication: Authentication): Principal =
                    Principal("synthetic-issuer", "synthetic-subject", admin, mfa)

                override fun requireGlobalMutation(authentication: Authentication, reason: String?) {}
            }
        }

        private fun <T> proxy(type: Class<T>, invocation: Invocation): T {
            return type.cast(
                Proxy.newProxyInstance(
                    InstitutionServiceBranchTest::class.java.classLoader,
                    arrayOf(type)
                ) { _, method, arguments -> invocation.call(method.name, arguments) }
            )
        }
    }
}
