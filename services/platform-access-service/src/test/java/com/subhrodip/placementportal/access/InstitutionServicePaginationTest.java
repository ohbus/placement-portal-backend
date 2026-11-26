package com.subhrodip.placementportal.access;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InstitutionServicePaginationTest {
    @Test
    void rejectsLimitsOutsideTheGovernedRange() {
        InstitutionService.InvalidRequestException belowMinimum = assertThrows(
                InstitutionService.InvalidRequestException.class,
                () -> InstitutionService.validateLimit(0));
        InstitutionService.InvalidRequestException aboveMaximum = assertThrows(
                InstitutionService.InvalidRequestException.class,
                () -> InstitutionService.validateLimit(101));

        assertEquals(PlatformError.PAGINATION_INVALID, belowMinimum.error());
        assertEquals(PlatformError.PAGINATION_INVALID, aboveMaximum.error());
    }

    @Test
    void acceptsGovernedBoundaryLimitsWithoutClamping() {
        assertEquals(1, InstitutionService.validateLimit(1));
        assertEquals(100, InstitutionService.validateLimit(100));
    }
}
