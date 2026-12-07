package com.subhrodip.placementportal.access

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class AuthorizationServiceDeepTest {
    @Test
    fun scopesMembershipAndFreshnessQueriesToTrustedIdentityAndRequiredCapability() {
        val jdbc = Jdbc()
        val before = Instant.now().minusSeconds(300)
        val service = AuthorizationService(jdbc.dataSource(), SOURCE)

        service.requireInstitutionMutation(authentication(false), INSTITUTION, "synthetic mutation")

        assertEquals("https://synthetic.example", jdbc.bindings[0][2])
        assertEquals("synthetic-subject", jdbc.bindings[0][3])
        assertInstanceOf(UUID::class.java, jdbc.bindings[0][1])
        assertEquals(
            mapOf(1 to "https://synthetic.example", 2 to "synthetic-subject", 3 to INSTITUTION, 4 to "topology.mutate"),
            jdbc.bindings[1]
        )
        val watermark = jdbc.bindings[2]
        assertEquals("platform-access-authorization", watermark[1])
        assertEquals(listOf("membership", "role", "permission"), listOf(watermark[2], watermark[3], watermark[4]))
        val cutoff = (watermark[5] as Timestamp).toInstant()
        assertTrue(!cutoff.isBefore(before) && !cutoff.isAfter(Instant.now().minusSeconds(300)))
        assertTrue(jdbc.sql[1].contains("institution.active"))
        assertTrue(jdbc.sql[1].contains("r.active"))
        assertTrue(jdbc.sql[1].contains("permission.active"))
        assertTrue(jdbc.sql[1].contains("m.active"))
    }

    @Test
    fun activeInstitutionLookupFailureCannotAuthorizeProvider() {
        val jdbc = Jdbc()
        jdbc.failureSql = "select active"
        val service = AuthorizationService(jdbc.dataSource(), SOURCE)

        val failure = assertThrows(PlatformException::class.java) {
            service.requireInstitutionRead(authentication(true), INSTITUTION, "synthetic read")
        }

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, failure.error())
        assertInstanceOf(SQLException::class.java, failure.cause)
    }

    @Test
    fun projectionLookupFailureCannotAuthorizeMembership() {
        val jdbc = Jdbc()
        jdbc.failureSql = "authorization_projection_watermarks"
        val service = AuthorizationService(jdbc.dataSource(), SOURCE)

        val failure = assertThrows(PlatformException::class.java) {
            service.hasInstitutionMembership(authentication(false), INSTITUTION)
        }

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, failure.error())
        assertInstanceOf(SQLException::class.java, failure.cause)
    }

    private class Jdbc {
        val sql = ArrayList<String>()
        val bindings = ArrayList<Map<Int, Any?>>()
        var failureSql: String? = null

        fun dataSource(): DataSource {
            return AuditJdbcFixture.proxy(DataSource::class.java) { _, method, _ ->
                if (method.name == "getConnection") connection() else null
            }
        }

        private fun connection(): Connection {
            return AuditJdbcFixture.proxy(Connection::class.java) { _, method, args ->
                if (method.name != "prepareStatement") return@proxy null
                val query = args[0] as String
                sql.add(query)
                val parameters = HashMap<Int, Any?>()
                bindings.add(parameters)
                AuditJdbcFixture.proxy(PreparedStatement::class.java) { _, operation, values ->
                    when {
                        operation.name.startsWith("set") -> {
                            parameters[values[0] as Int] = values[1]
                            null
                        }

                        operation.name == "executeUpdate" -> 1
                        operation.name == "executeQuery" -> {
                            if (failureSql != null && query.contains(failureSql!!)) {
                                throw SQLException("synthetic outage")
                            }
                            AuditJdbcFixture.proxy(ResultSet::class.java) { _, getter, _ ->
                                when (getter.name) {
                                    "next", "getBoolean" -> true
                                    "getInt" -> 3
                                    else -> null
                                }
                            }
                        }

                        else -> null
                    }
                }
            }
        }
    }

    companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000091")
        private const val SOURCE = "synthetic-assurance"

        private fun authentication(admin: Boolean): Authentication {
            return Authentication.build(
                "synthetic-subject",
                if (admin) listOf("platform-super-admin") else emptyList(),
                mapOf(
                    "iss" to "https://synthetic.example",
                    "email" to "unused@example.test",
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to SOURCE
                )
            )
        }
    }
}
