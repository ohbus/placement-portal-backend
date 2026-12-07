package com.subhrodip.placementportal.gateway

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

internal class GatewayModelCoverageTest {
    @Test
    fun wireModelsRetainAllSyntheticFields() {
        val campus = Campus(ID, ID, "synthetic-campus", true)
        val department = Department(ID, ID, ID, "synthetic-department", true)
        val institution = Institution(ID, "synthetic-institution", "UNIVERSITY", ID, true)
        val relationship = Relationship(ID, ID, ID, "AFFILIATED", true)
        val audit = AuditRecord(
            ID, "synthetic-issuer", "synthetic-subject", "READ", "SUCCESS",
            ID, "GLOBAL", ID, ID, "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", Instant.EPOCH
        )
        val campusCommand = CampusCommand(ID, "synthetic-campus", true, "synthetic reason", "MFA_RECENT")
        val departmentCommand = DepartmentCommand(
            ID, ID, "synthetic-department", true, "synthetic reason", "MFA_RECENT"
        )
        val institutionCommand = InstitutionCommand(
            "synthetic-institution", "UNIVERSITY", ID, "synthetic reason", "MFA_RECENT"
        )
        val relationshipCommand = RelationshipCommand(
            ID, ID, "AFFILIATED", true, "synthetic reason", "MFA_RECENT"
        )

        assertEquals(ID, campus.campusId)
        assertEquals(ID, department.departmentId)
        assertEquals(ID, institution.institutionId)
        assertEquals(ID, relationship.relationshipId)
        assertEquals(ID, audit.auditId)
        assertEquals("synthetic-campus", campusCommand.name)
        assertEquals(ID, departmentCommand.campusId)
        assertEquals("UNIVERSITY", institutionCommand.type)
        assertEquals("AFFILIATED", relationshipCommand.relationshipType)

        assertTrue(CampusPage(listOf(campus), 20, null, false).items.contains(campus))
        assertTrue(DepartmentPage(listOf(department), 20, null, false).items.contains(department))
        assertTrue(InstitutionPage(listOf(institution), 20, null, false).items.contains(institution))
        assertTrue(RelationshipPage(listOf(relationship), 20, null, false).items.contains(relationship))
        assertEquals(1, AuditPage(listOf(audit), 20, null, false).items.size)
    }

    companion object {
        private val ID = UUID.fromString("00000000-0000-0000-0000-000000000301")
    }
}
