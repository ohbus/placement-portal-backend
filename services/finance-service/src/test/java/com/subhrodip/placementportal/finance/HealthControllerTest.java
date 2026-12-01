package com.subhrodip.placementportal.finance;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class HealthControllerTest {
    @Test
    void reportsServiceHealth() {
        assertEquals("UP", new HealthController().health().get("status"));
    }
}
