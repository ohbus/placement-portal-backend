package com.subhrodip.placementportal.access

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.sql.Timestamp
import java.time.Instant
import java.util.Base64
import java.util.UUID

internal class AuditSearchServiceTest {
    @Test
    fun rejectsNonW3cTraceparentBeforeAuthorizationOrPersistence() {
        val jdbc = AuditJdbcFixture()
        val service = AuditSearchService(jdbc.dataSource(), AuthorizationService(jdbc.dataSource(), "synthetic"))
        val authentication = Authentication.build("subject-123", emptyList(), emptyMap())

        val exception = assertThrows(PlatformException::class.java) {
            service.search(
                authentication,
                25,
                null,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                null,
                null,
                null,
                null,
                null,
                "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                null,
                null,
                "audit review",
                UUID.randomUUID(),
                null
            )
        }

        assertEquals(PlatformError.INVALID_REQUEST, exception.error())
    }

    @Test
    fun rejectsMalformedFiltersBeforeOpeningDatabase() {
        val service = service(AuditJdbcFixture())
        for (limit in listOf(0, 101)) {
            assertInvalid(
                service, limit, null, FROM, TO, null, null, null, null, null, null,
                PlatformError.PAGINATION_INVALID
            )
        }
        for (from in arrayOf(null, "", "bad", TO, "2025-01-01T00:00:00Z")) {
            assertInvalid(service, 25, null, from, TO, null, null, null, null, null, null, PlatformError.INVALID_REQUEST)
        }
        for (issuer in listOf(" ", "x".repeat(501))) {
            assertInvalid(
                service, 25, null, FROM, TO, issuer, null, null, null, null, null,
                PlatformError.INVALID_REQUEST
            )
        }
        assertInvalid(service, 25, null, FROM, TO, null, " ", null, null, null, null, PlatformError.INVALID_REQUEST)
        assertInvalid(
            service, 25, null, FROM, TO, null, null, "x".repeat(201), null, null, null,
            PlatformError.INVALID_REQUEST
        )
        assertInvalid(service, 25, null, FROM, TO, null, null, null, "UNKNOWN", null, null, PlatformError.INVALID_REQUEST)
        assertInvalid(service, 25, null, FROM, TO, null, null, null, null, null, "UNKNOWN", PlatformError.INVALID_REQUEST)
        assertInvalid(
            service, 25, null, FROM, TO, null, null, null, null, null, "INSTITUTION",
            PlatformError.INVALID_REQUEST
        )
        assertInvalid(
            service, 25, null, FROM, TO, null, null, null, null, UUID.randomUUID(), null,
            PlatformError.INVALID_REQUEST
        )
        for (cursor in listOf("%", encode("bad"), encode("bad|bad"), encode("$FROM|bad"))) {
            assertInvalid(service, 25, cursor, FROM, TO, null, null, null, null, null, null, PlatformError.INVALID_CURSOR)
        }
    }

    @Test
    fun pagesWithStableCursorAndBindsAllFiltersAndAuditContext() {
        val jdbc = AuditJdbcFixture()
        val firstId = UUID.randomUUID()
        val institution = UUID.randomUUID()
        val correlation = UUID.randomUUID()
        jdbc.queries.add(listOf(row(firstId, "subject"), row(UUID.randomUUID(), null)))
        val page = service(jdbc).search(
            ADMIN, 1, encode("$TO|$firstId"), FROM, TO,
            "issuer", "subject", "audit.search", "DENIED", correlation,
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", institution, "INSTITUTION",
            "synthetic review", correlation, null
        )
        assertTrue(page.hasNext())
        assertEquals(1, page.items().size)
        assertEquals(encode("$FROM|$firstId"), page.nextCursor())
        assertTrue(jdbc.sql[0].contains("audit_id < ?"))
        assertEquals(2, jdbc.bindings[0][14])
        assertEquals(institution, jdbc.bindings[0][9])
        assertEquals(correlation, jdbc.bindings[1][6])
        assertEquals("synthetic review", jdbc.bindings[1][5])
    }

    @Test
    fun emptyAndLegacyRowsHaveNoNextPageAndDefaultToGlobalScope() {
        for (rows in listOf(emptyList(), listOf(row(UUID.randomUUID(), null)))) {
            val jdbc = AuditJdbcFixture()
            jdbc.queries.add(rows)
            val page = service(jdbc).search(
                ADMIN, 100, " ", FROM, TO, null, null, null, "SUCCESS", null,
                null, null, "GLOBAL_PROVIDER", "synthetic review", UUID.randomUUID(), null
            )
            assertFalse(page.hasNext())
            assertNull(page.nextCursor())
            if (rows.isNotEmpty()) assertEquals("legacy-subject", page.items()[0].actorSubject())
            assertEquals("GLOBAL_PROVIDER", jdbc.bindings[0][4])
        }
    }

    @Test
    fun denialAuditAndDatabaseFailuresAreGoverned() {
        val jdbc = AuditJdbcFixture()
        val service = service(jdbc)
        val correlation = UUID.randomUUID()
        service.recordDenied(ADMIN, "synthetic review", correlation, null)
        assertTrue(jdbc.sql[0].contains("'DENIED'"))
        assertEquals("synthetic-issuer", jdbc.bindings[0][3])
        jdbc.fail = true
        assertEquals(
            PlatformError.DATABASE_UNAVAILABLE,
            assertThrows(PlatformException::class.java) {
                service.recordDenied(ADMIN, "synthetic review", correlation, null)
            }.error()
        )
        assertEquals(
            PlatformError.DATABASE_UNAVAILABLE,
            assertThrows(PlatformException::class.java) {
                service.search(
                    ADMIN, 1, null, FROM, TO, null, null, null, null, null, null, null,
                    null, "synthetic review", correlation, null
                )
            }.error()
        )
    }

    companion object {
        private val ADMIN = Authentication.build(
            "synthetic-admin",
            listOf("platform-super-admin"),
            mapOf("iss" to "synthetic-issuer", "mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "synthetic")
        )
        private const val FROM = "2026-01-01T00:00:00Z"
        private const val TO = "2026-01-02T00:00:00Z"

        private fun service(jdbc: AuditJdbcFixture): AuditSearchService {
            return AuditSearchService(
                jdbc.dataSource(),
                object : AuthorizationService(jdbc.dataSource(), "synthetic") {
                    override fun requireGlobalRead(authentication: Authentication, reason: String?) {}

                    override fun principal(authentication: Authentication): Principal =
                        Principal("synthetic-issuer", "synthetic-admin", true, true)
                }
            )
        }

        private fun assertInvalid(
            service: AuditSearchService,
            limit: Int,
            cursor: String?,
            from: String?,
            to: String?,
            issuer: String?,
            subject: String?,
            action: String?,
            outcome: String?,
            institution: UUID?,
            scope: String?,
            error: PlatformError
        ) {
            assertEquals(
                error,
                assertThrows(PlatformException::class.java) {
                    service.search(
                        ADMIN, limit, cursor, from, to, issuer, subject, action, outcome,
                        null, null, institution, scope, "synthetic review", UUID.randomUUID(), null
                    )
                }.error()
            )
        }

        private fun row(id: UUID, subject: String?): Map<String, Any?> {
            val row = HashMap<String, Any?>()
            row["audit_id"] = id
            row["actor_issuer"] = "issuer"
            row["actor_subject"] = subject
            row["actor_id"] = "legacy-subject"
            row["created_at"] = Timestamp.from(Instant.parse(FROM))
            return row
        }

        private fun encode(value: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))
    }
}
