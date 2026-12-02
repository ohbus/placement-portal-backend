package com.subhrodip.placementportal.admin;

import io.micronaut.http.HttpStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdminUiControllerTest {
    @Test
    void missingStaticAssetFailsClosed() {
        AdminUiController controller = new AdminUiController();

        assertEquals(HttpStatus.NOT_FOUND,
                controller.assetResponse("/static/missing.js", "application/javascript").getStatus());
    }
}
