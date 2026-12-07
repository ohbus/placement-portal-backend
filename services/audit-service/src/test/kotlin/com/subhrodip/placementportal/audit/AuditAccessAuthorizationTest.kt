package com.subhrodip.placementportal.audit

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

internal class AuditAccessAuthorizationTest {
    @Test
    fun requiresAnInstitutionScopedAuditReaderAndReason() {
        val operator = Authentication.build(
            "operator",
            listOf("audit-reader"),
            mapOf("institution_id" to INSTITUTION.toString()),
        )

        assertEquals(INSTITUTION, AuditAccessAuthorization.institution(operator))
        assertTrue(AuditAccessAuthorization.canRead(operator, "investigate access"))
        assertFalse(AuditAccessAuthorization.canRead(operator, " "))
        assertFalse(
            AuditAccessAuthorization.canRead(
                Authentication.build("student", emptyList(), mapOf("institution_id" to INSTITUTION.toString())),
                "investigate access",
            ),
        )
        assertNull(
            AuditAccessAuthorization.institution(
                Authentication.build("operator", listOf("audit-reader"), mapOf("institution_id" to "not-a-uuid")),
            ),
        )
        assertFalse(AuditAccessAuthorization.canRead(null, "investigate access"))
        assertNull(AuditAccessAuthorization.institution(null))
        assertNull(
            AuditAccessAuthorization.institution(
                Authentication.build("", listOf("audit-reader"), mapOf("institution_id" to INSTITUTION.toString())),
            ),
        )
        assertNull(
            AuditAccessAuthorization.institution(
                Authentication.build(nullRef(), listOf("audit-reader"), mapOf("institution_id" to INSTITUTION.toString())),
            ),
        )
        assertNull(
            AuditAccessAuthorization.institution(
                Authentication.build("operator", listOf("audit-reader"), emptyMap()),
            ),
        )
        assertFalse(
            AuditAccessAuthorization.canRead(
                Authentication.build("operator", listOf("audit-reader"), emptyMap()),
                "review",
            ),
        )
        assertFalse(
            AuditAccessAuthorization.canRead(
                Authentication.build("operator", listOf("audit-reader"), mapOf("institution_id" to INSTITUTION.toString())),
                null,
            ),
        )
        assertTrue(
            AuditAccessAuthorization.canRead(
                Authentication.build("operator", listOf("ROLE_AUDIT_READER"), mapOf("institution_id" to INSTITUTION.toString())),
                "review",
            ),
        )
        assertTrue(
            AuditAccessAuthorization.canRead(
                Authentication.build("operator", listOf("institution-operator"), mapOf("institution_id" to INSTITUTION.toString())),
                "review",
            ),
        )
        assertTrue(
            AuditAccessAuthorization.canRead(
                Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
                "review",
            ),
        )
        assertFalse(
            AuditAccessAuthorization.canRead(
                Authentication.build("operator", listOf<String?>(null), mapOf("institution_id" to INSTITUTION.toString())),
                "review",
            ),
        )
    }

    private companion object {
        private val INSTITUTION = UUID.randomUUID()

        @Suppress("UNCHECKED_CAST")
        private fun <T> nullRef(): T = null as T
    }
}
