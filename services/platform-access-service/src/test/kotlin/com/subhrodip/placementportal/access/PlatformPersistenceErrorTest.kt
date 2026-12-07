package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

internal class PlatformPersistenceErrorTest {
    @Test
    fun mapsAuditDatabaseFailureToRetryableDatabaseUnavailable() {
        val authorization = authorizedWithoutDatabase()
        val service = AuditSearchService(failingDataSource(), authorization)

        val exception = assertThrows(PlatformException::class.java) {
            service.search(
                ADMIN, 10, null,
                "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", null, null,
                null, null, null, null, null, null, "audit review", UUID.randomUUID(), null
            )
        }

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error())
        assertEquals(503, exception.error().status().code)
        assertTrue(exception.error().retryable())
    }

    @Test
    fun mapsInstitutionDatabaseFailureToRetryableDatabaseUnavailable() {
        val service = InstitutionService(failingDataSource(), ObjectMapper(), authorizedWithoutDatabase())

        val exception = assertThrows(PlatformException::class.java) {
            service.list(ADMIN, 10, null, "support review", UUID.randomUUID(), null)
        }

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error())
        assertEquals(503, exception.error().status().code)
        assertTrue(exception.error().retryable())
    }

    @Test
    fun mapsAuditWriteFailureToRetryableDatabaseUnavailable() {
        val service = AuditSearchService(failingDataSource(), authorizedWithoutDatabase())

        val exception = assertThrows(PlatformException::class.java) {
            service.recordDenied(ADMIN, "support review", UUID.randomUUID(), null)
        }

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error())
        assertTrue(exception.error().retryable())
    }

    @Test
    fun mapsAuthorizationDatabaseFailureToRetryableDatabaseUnavailable() {
        val service = AuthorizationService(failingDataSource(), "synthetic-test-only")

        val exception = assertThrows(PlatformException::class.java) {
            service.principal(ADMIN)
        }

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error())
        assertTrue(exception.error().retryable())
    }

    @Test
    fun mapsAuthorizationProjectionDatabaseFailureToDatabaseUnavailable() {
        val listener = AuthorizationProjectionListener(
            failingDataSource(),
            ObjectMapper(),
            AuthorizationService(failingDataSource(), "synthetic-test-only")
        )

        val exception = assertThrows(GovernedException::class.java) {
            listener.membershipChanged("{\"id\":\"00000000-0000-0000-0000-000000000001\",\"data\":{}}")
        }

        assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, exception.definition())
    }

    @Test
    fun mapsTopologyDatabaseFailureToRetryableDatabaseUnavailable() {
        val service = TopologyService(failingDataSource(), ObjectMapper(), authorizedWithoutDatabase())

        val exception = assertThrows(PlatformException::class.java) {
            service.listCampuses(
                ADMIN,
                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                10,
                null,
                "support review",
                UUID.randomUUID(),
                null
            )
        }

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error())
        assertTrue(exception.error().retryable())
    }

    companion object {
        private val ADMIN = Authentication.build(
            "subject-123",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only"
            )
        )

        private fun authorizedWithoutDatabase(): AuthorizationService {
            return object : AuthorizationService(failingDataSource(), "synthetic-test-only") {
                override fun principal(authentication: Authentication): Principal =
                    Principal("https://issuer.example", authentication.name, true, true)

                override fun requireInstitutionRead(authentication: Authentication, institutionId: UUID?, reason: String?) {}
            }
        }

        private fun failingDataSource(): DataSource {
            return Proxy.newProxyInstance(
                PlatformPersistenceErrorTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") {
                    throw SQLException("synthetic database details must stay internal")
                }
                throw UnsupportedOperationException(method.name)
            } as DataSource
        }
    }
}
