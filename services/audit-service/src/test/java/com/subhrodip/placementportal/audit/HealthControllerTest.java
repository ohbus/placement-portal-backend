package com.subhrodip.placementportal.audit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class HealthControllerTest {
    @Test
    void reportsReadyStatus() {
        assertEquals("UP", new HealthController().health().get("status"));
    }
}
