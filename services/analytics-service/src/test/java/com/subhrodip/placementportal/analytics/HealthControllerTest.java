package com.subhrodip.placementportal.analytics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthControllerTest {
    @Test
    void reportsUp() {
        assertEquals("UP", new HealthController().health().get("status"));
    }
}
