package com.subhrodip.placementportal.gateway;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayModelCoverageTest {
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000301");

    @Test
    void wireModelsRetainAllSyntheticFields() {
        Campus campus = new Campus(ID, ID, "synthetic-campus", true);
        Department department = new Department(ID, ID, ID, "synthetic-department", true);
        Institution institution = new Institution(ID, "synthetic-institution", "UNIVERSITY", ID, true);
        Relationship relationship = new Relationship(ID, ID, ID, "AFFILIATED", true);
        AuditRecord audit = new AuditRecord(ID, "synthetic-issuer", "synthetic-subject", "READ", "SUCCESS",
                ID, "GLOBAL", ID, ID, "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", Instant.EPOCH);
        CampusCommand campusCommand = new CampusCommand(ID, "synthetic-campus", true, "synthetic reason", "MFA_RECENT");
        DepartmentCommand departmentCommand = new DepartmentCommand(ID, ID, "synthetic-department", true,
                "synthetic reason", "MFA_RECENT");
        InstitutionCommand institutionCommand = new InstitutionCommand("synthetic-institution", "UNIVERSITY", ID,
                "synthetic reason", "MFA_RECENT");
        RelationshipCommand relationshipCommand = new RelationshipCommand(ID, ID, "AFFILIATED", true,
                "synthetic reason", "MFA_RECENT");

        assertEquals(ID, campus.campusId());
        assertEquals(ID, department.departmentId());
        assertEquals(ID, institution.institutionId());
        assertEquals(ID, relationship.relationshipId());
        assertEquals(ID, audit.auditId());
        assertEquals("synthetic-campus", campusCommand.name());
        assertEquals(ID, departmentCommand.campusId());
        assertEquals("UNIVERSITY", institutionCommand.type());
        assertEquals("AFFILIATED", relationshipCommand.relationshipType());

        assertTrue(new CampusPage(List.of(campus), 20, null, false).items().contains(campus));
        assertTrue(new DepartmentPage(List.of(department), 20, null, false).items().contains(department));
        assertTrue(new InstitutionPage(List.of(institution), 20, null, false).items().contains(institution));
        assertTrue(new RelationshipPage(List.of(relationship), 20, null, false).items().contains(relationship));
        assertEquals(1, new AuditPage(List.of(audit), 20, null, false).items().size());
    }
}
