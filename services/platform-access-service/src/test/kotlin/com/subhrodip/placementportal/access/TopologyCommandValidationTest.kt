package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

internal class TopologyCommandValidationTest {
    @Test
    fun requiresRecentMfaAssuranceAtTheTopologyBoundary() {
        assertThrows(PlatformException::class.java) { TopologyService.validateMfaAssurance(null) }
        assertThrows(PlatformException::class.java) { TopologyService.validateMfaAssurance("acr-2") }
        assertDoesNotThrow { TopologyService.validateMfaAssurance("MFA_RECENT") }
    }

    @Test
    fun rejectsMissingMfaBeforeInvokingTheTopologyService() {
        val dataSource = AuditJdbcFixture().dataSource()
        val controller = TopologyController(
            TopologyService(dataSource, ObjectMapper(), AuthorizationService(dataSource, "synthetic"))
        )
        val response = controller.createCampus(
            Authentication.build("synthetic-actor"),
            CampusCommand(UUID.randomUUID(), "Synthetic campus", true, "synthetic", null),
            "synthetic-key",
            "00000000-0000-0000-0000-000000000010",
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        )

        assertEquals(400, response.status.code)
    }
}
