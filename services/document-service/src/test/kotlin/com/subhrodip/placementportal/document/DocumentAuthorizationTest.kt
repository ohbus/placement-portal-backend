package com.subhrodip.placementportal.document

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

internal class DocumentAuthorizationTest {
    @Test
    fun missingAuthenticationFailsClosed() {
        val exception = assertThrows(DocumentException::class.java) {
            DocumentService.authorize(null, UUID.randomUUID())
        }

        assertEquals(DocumentException.Code.FORBIDDEN, exception.code())
    }

    @Test
    fun missingInstitutionClaimFailsClosed() {
        val authentication = Authentication.build("subject", emptyMap())

        val exception = assertThrows(DocumentException::class.java) {
            DocumentService.authorize(authentication, UUID.randomUUID())
        }

        assertEquals(DocumentException.Code.FORBIDDEN, exception.code())
    }

    @Test
    fun blankPrincipalAndMissingInstitutionFailClosed() {
        val blankPrincipal = Authentication.build("", mapOf("institution_id" to UUID.randomUUID().toString()))
        assertEquals(
            DocumentException.Code.FORBIDDEN,
            assertThrows(DocumentException::class.java) {
                DocumentService.authorize(blankPrincipal, UUID.randomUUID())
            }.code()
        )
        val validPrincipal = Authentication.build("subject", mapOf("institution_id" to UUID.randomUUID().toString()))
        assertEquals(
            DocumentException.Code.FORBIDDEN,
            assertThrows(DocumentException::class.java) {
                DocumentService.authorize(validPrincipal, null)
            }.code()
        )
    }
}
