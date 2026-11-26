package com.subhrodip.placementportal.access;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TopologyCommandValidationTest {
    @Test
    void requiresRecentMfaAssuranceAtTheTopologyBoundary() {
        assertThrows(PlatformException.class, () -> TopologyService.validateMfaAssurance(null));
        assertThrows(PlatformException.class, () -> TopologyService.validateMfaAssurance("acr-2"));
        assertDoesNotThrow(() -> TopologyService.validateMfaAssurance("MFA_RECENT"));
    }

    @Test
    void rejectsMissingMfaBeforeInvokingTheTopologyService() {
        TopologyController controller = new TopologyController(null);
        var response = controller.createCampus(null,
                new CampusCommand(UUID.randomUUID(), "Synthetic campus", true, "synthetic", null),
                "synthetic-key", "00000000-0000-0000-0000-000000000010",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");

        assertEquals(400, response.getStatus().getCode());
    }
}
