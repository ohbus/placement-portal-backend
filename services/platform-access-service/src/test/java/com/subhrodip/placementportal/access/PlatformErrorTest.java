package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformErrorTest {
    @Test
    void aliasesRemainCatalogBacked() {
        for (PlatformError error : PlatformError.values()) {
            assertTrue(ErrorCatalog.contains(error.definition()));
            assertEquals(error.definition().httpStatus(), error.status().getCode());
        }
    }
}
