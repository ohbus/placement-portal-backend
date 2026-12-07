package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.ErrorDefinition
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

internal class AuthorizationServiceBranchTest {
    @Test
    fun globalReadAndMutationRequireSuperAdminRecentMfaAndReason() {
        val service = service(true, true, true)
        val admin = authentication("admin", true, true)

        assertDoesNotThrow { service.requireGlobalRead(admin, "synthetic read") }
        assertDoesNotThrow { service.requireGlobalMutation(admin, "synthetic mutate") }
        assertDenied(
            { service.requireGlobalRead(authentication("user", false, true), "synthetic read") },
            ErrorCatalog.ACCESS_DENIED
        )
        assertDenied(
            { service.requireGlobalRead(authentication("admin", true, false), "synthetic read") },
            ErrorCatalog.MFA_REQUIRED
        )
    }

    @Test
    fun superAdminInstitutionAccessRequiresActiveInstitution() {
        val service = service(true, true, true)
        val admin = authentication("admin", true, true)

        assertDoesNotThrow { service.requireInstitutionRead(admin, INSTITUTION, "synthetic read") }
        assertDoesNotThrow { service.requireInstitutionMutation(admin, INSTITUTION, "synthetic mutate") }
        assertDoesNotThrow {
            service.requireRelationshipMutation(
                admin,
                INSTITUTION,
                UUID.fromString("00000000-0000-0000-0000-000000000012"),
                "synthetic relationship"
            )
        }

        val inactive = service(false, true, true)
        assertDenied(
            { inactive.requireInstitutionRead(admin, INSTITUTION, "synthetic read") },
            ErrorCatalog.INACTIVE_AUTHORITY
        )
        assertFalse(inactive.hasInstitutionMembership(admin, INSTITUTION))
        val missing = AuthorizationService(dataSourceWithProjectionCount(3), SOURCE)
        assertFalse(missing.hasInstitutionMembership(admin, INSTITUTION))

        val stale = service(true, false, true)
        assertDenied(
            { stale.requireInstitutionRead(authentication("admin", true, false), INSTITUTION, "synthetic read") },
            PlatformError.MFA_REQUIRED.definition()
        )
        assertFalse(stale.hasInstitutionMembership(authentication("admin", true, false), INSTITUTION))
        assertDenied(
            {
                service(true, true, true).requireInstitutionMutation(
                    authentication("admin", true, false),
                    INSTITUTION,
                    "synthetic mutate"
                )
            },
            PlatformError.MFA_REQUIRED.definition()
        )
        assertDenied(
            {
                service(true, true, true).requireRelationshipMutation(
                    authentication("admin", true, false),
                    INSTITUTION,
                    INSTITUTION,
                    "synthetic relationship"
                )
            },
            PlatformError.MFA_REQUIRED.definition()
        )
        assertTrue(service(true, true, true).hasInstitutionMembership(admin, INSTITUTION))
    }

    @Test
    fun ordinaryMembersAreAuthorizedOnlyForFreshScopedMemberships() {
        val service = service(true, true, true)
        val user = authentication("user", false, true)

        assertDoesNotThrow { service.requireInstitutionRead(user, INSTITUTION, "synthetic read") }
        assertDoesNotThrow { service.requireInstitutionMutation(user, INSTITUTION, "synthetic mutate") }
        assertTrue(service.hasInstitutionMembership(user, INSTITUTION))

        val denied = service(true, true, false)
        assertDenied({ denied.requireInstitutionRead(user, INSTITUTION, "synthetic read") }, ErrorCatalog.RESOURCE_HIDDEN)
        assertDenied(
            { denied.requireInstitutionMutation(user, INSTITUTION, "synthetic mutate") },
            PlatformError.AUTHORIZATION_DENIED.definition()
        )
        assertFalse(denied.hasInstitutionMembership(user, INSTITUTION))
    }

    @Test
    fun relationshipMutationRequiresBothInstitutionMemberships() {
        val second = UUID.fromString("00000000-0000-0000-0000-000000000012")
        val user = authentication("user", false, true)

        assertDoesNotThrow {
            service(true, true, true).requireRelationshipMutation(user, INSTITUTION, second, "synthetic relationship")
        }
        assertDenied(
            { service(true, true, false).requireRelationshipMutation(user, INSTITUTION, second, "synthetic relationship") },
            PlatformError.AUTHORIZATION_DENIED.definition()
        )

        val secondDenied = AuthorizationService(sequentialMembershipDataSource(), SOURCE)
        assertDenied(
            { secondDenied.requireRelationshipMutation(user, INSTITUTION, second, "synthetic relationship") },
            PlatformError.AUTHORIZATION_DENIED.definition()
        )
    }

    @Test
    fun nullInstitutionAndUnavailableDatabaseFailClosed() {
        val service = service(true, true, true)
        assertFalse(service.hasInstitutionMembership(authentication("admin", true, true), null))
        assertDenied(
            { service.requireInstitutionRead(authentication("admin", true, true), null, "synthetic read") },
            PlatformError.INSTITUTION_INACTIVE.definition()
        )
        val user = authentication("user", false, true)
        assertFalse(service.hasInstitutionMembership(user, null))
        assertDenied(
            { service.requireInstitutionRead(user, null, "synthetic read") },
            ErrorCatalog.RESOURCE_HIDDEN
        )
        assertDenied(
            { service.requireInstitutionMutation(user, null, "synthetic mutate") },
            PlatformError.AUTHORIZATION_DENIED.definition()
        )
        assertDenied(
            { service.requireRelationshipMutation(user, null, INSTITUTION, "synthetic relationship") },
            PlatformError.AUTHORIZATION_DENIED.definition()
        )
        assertDenied(
            { service.requireRelationshipMutation(user, INSTITUTION, null, "synthetic relationship") },
            PlatformError.AUTHORIZATION_DENIED.definition()
        )

        val unavailable = AuthorizationService(failingDataSource(), SOURCE)
        assertThrows(PlatformException::class.java) {
            unavailable.hasInstitutionMembership(authentication("user", false, true), INSTITUTION)
        }
    }

    @Test
    fun realmRoleClaimsMustBeCollectionsOfExpectedRole() {
        val service = service(true, true, true)
        val scalar = Authentication.build(
            "user",
            emptyList(),
            mapOf("iss" to ISSUER, "realm_access" to "platform-super-admin")
        )
        val scalarRoles = Authentication.build(
            "user",
            emptyList(),
            mapOf("iss" to ISSUER, "realm_access" to mapOf("roles" to "platform-super-admin"))
        )

        assertFalse(service.principal(scalar).superAdmin())
        assertFalse(service.principal(scalarRoles).superAdmin())
    }

    @Test
    fun blankIdentityAttributesAreRejected() {
        val service = service(true, true, true)
        assertThrows(AuthorizationService.AccessDeniedException::class.java) {
            service.principal(Authentication.build("user", emptyList(), mapOf("iss" to " ")))
        }
        assertThrows(AuthorizationService.AccessDeniedException::class.java) {
            service.principal(Authentication.build(" ", emptyList(), mapOf("iss" to ISSUER)))
        }
        assertThrows(IllegalStateException::class.java) { AuthorizationService(noopDataSource(), null) }

        val nullSubject = object : Authentication {
            override fun getName(): String? = null
            override fun getAttributes(): Map<String, Any> = mapOf("iss" to ISSUER)
        }
        assertThrows(AuthorizationService.AccessDeniedException::class.java) { service.principal(nullSubject) }
    }

    @Test
    fun projectionCountMustBeCompleteAndMembershipDatabaseErrorsDeny() {
        val user = authentication("user", false, true)
        val incomplete = AuthorizationService(dataSourceWithProjectionCount(2), SOURCE)
        assertFalse(incomplete.hasInstitutionMembership(user, INSTITUTION))
        assertFalse(service(true, false, true).hasInstitutionMembership(user, INSTITUTION))

        val failingMembership = AuthorizationService(failingMembershipDataSource(), SOURCE)
        assertThrows(PlatformException::class.java) { failingMembership.hasInstitutionMembership(user, INSTITUTION) }
    }

    @Test
    fun blankMfaSourceConfigurationIsRejected() {
        assertThrows(IllegalStateException::class.java) { AuthorizationService(noopDataSource(), " ") }
    }

    companion object {
        private const val ISSUER = "https://synthetic-issuer"
        private const val SOURCE = "synthetic-test-only"
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000011")

        private fun service(active: Boolean, fresh: Boolean, membership: Boolean): AuthorizationService =
            AuthorizationService(dataSource(active, fresh, membership), SOURCE)

        private fun authentication(subject: String, admin: Boolean, mfa: Boolean): Authentication {
            return Authentication.build(
                subject,
                if (admin) listOf("platform-super-admin") else emptyList(),
                mapOf(
                    "iss" to ISSUER,
                    "mfa_assurance" to if (mfa) "MFA_RECENT" else "MFA_REQUIRED",
                    "mfa_assurance_source" to SOURCE
                )
            )
        }

        private fun dataSource(active: Boolean, fresh: Boolean, membership: Boolean): DataSource {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") connection(active, fresh, membership)
                else defaultValue(method.returnType)
            } as DataSource
        }

        private fun failingDataSource(): DataSource {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") throw SQLException("synthetic outage")
                defaultValue(method.returnType)
            } as DataSource
        }

        private fun noopDataSource(): DataSource = dataSource(true, true, true)

        private fun dataSourceWithProjectionCount(count: Int): DataSource {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") connectionWithProjectionCount(count)
                else defaultValue(method.returnType)
            } as DataSource
        }

        private fun connectionWithProjectionCount(count: Int): Connection {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(Connection::class.java)
            ) { _, method, args ->
                if (method.name == "prepareStatement") countStatement(args[0] as String, count)
                else defaultValue(method.returnType)
            } as Connection
        }

        private fun countStatement(sql: String, count: Int): PreparedStatement {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(PreparedStatement::class.java)
            ) { _, method, _ ->
                when (method.name) {
                    "executeUpdate" -> 1
                    "executeQuery" -> {
                        val row = sql.contains("authorization_projection_watermarks") || sql.contains("from principals")
                        resultSet(row, true, count)
                    }

                    else -> defaultValue(method.returnType)
                }
            } as PreparedStatement
        }

        private fun failingMembershipDataSource(): DataSource {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") failingMembershipConnection()
                else defaultValue(method.returnType)
            } as DataSource
        }

        private fun failingMembershipConnection(): Connection {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(Connection::class.java)
            ) { _, method, args ->
                if (method.name == "prepareStatement") failingMembershipStatement(args[0] as String)
                else defaultValue(method.returnType)
            } as Connection
        }

        private fun failingMembershipStatement(sql: String): PreparedStatement {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(PreparedStatement::class.java)
            ) { _, method, _ ->
                when {
                    method.name == "executeUpdate" -> 1
                    method.name == "executeQuery" && sql.contains("authorization_projection_watermarks") ->
                        resultSet(true, true, 3)

                    method.name == "executeQuery" -> throw SQLException("synthetic membership outage")
                    else -> defaultValue(method.returnType)
                }
            } as PreparedStatement
        }

        private fun sequentialMembershipDataSource(): DataSource {
            val membershipQueries = AtomicInteger()
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") sequentialConnection(membershipQueries)
                else defaultValue(method.returnType)
            } as DataSource
        }

        private fun sequentialConnection(membershipQueries: AtomicInteger): Connection {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(Connection::class.java)
            ) { _, method, args ->
                if (method.name == "prepareStatement") sequentialStatement(args[0] as String, membershipQueries)
                else defaultValue(method.returnType)
            } as Connection
        }

        private fun sequentialStatement(sql: String, membershipQueries: AtomicInteger): PreparedStatement {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(PreparedStatement::class.java)
            ) { _, method, _ ->
                when (method.name) {
                    "executeUpdate" -> 1
                    "executeQuery" -> {
                        val row = sql.contains("authorization_projection_watermarks") ||
                            (sql.contains("from principals") && membershipQueries.incrementAndGet() == 1)
                        resultSet(row, true, 3)
                    }

                    else -> defaultValue(method.returnType)
                }
            } as PreparedStatement
        }

        private fun connection(active: Boolean, fresh: Boolean, membership: Boolean): Connection {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(Connection::class.java)
            ) { _, method, args ->
                if (method.name == "prepareStatement") statement(args[0] as String, active, fresh, membership)
                else defaultValue(method.returnType)
            } as Connection
        }

        private fun statement(sql: String, active: Boolean, fresh: Boolean, membership: Boolean): PreparedStatement {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(PreparedStatement::class.java)
            ) { _, method, _ ->
                when (method.name) {
                    "executeUpdate" -> 1
                    "executeQuery" -> {
                        val row = when {
                            sql.contains("authorization_projection_watermarks") -> fresh
                            sql.contains("from principals") -> membership
                            else -> true
                        }
                        resultSet(row, active, if (fresh) 3 else 0)
                    }

                    else -> defaultValue(method.returnType)
                }
            } as PreparedStatement
        }

        private fun resultSet(row: Boolean, active: Boolean, projectionCount: Int): ResultSet {
            return Proxy.newProxyInstance(
                AuthorizationServiceBranchTest::class.java.classLoader,
                arrayOf(ResultSet::class.java)
            ) { _, method, _ ->
                when (method.name) {
                    "next" -> row
                    "getBoolean" -> active
                    "getInt" -> projectionCount
                    else -> defaultValue(method.returnType)
                }
            } as ResultSet
        }

        private fun assertDenied(operation: () -> Unit, definition: ErrorDefinition) {
            val exception = assertThrows(AuthorizationService.AccessDeniedException::class.java) { operation() }
            assertEquals(definition, exception.error().definition())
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
