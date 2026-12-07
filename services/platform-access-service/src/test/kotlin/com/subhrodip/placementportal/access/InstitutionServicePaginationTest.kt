package com.subhrodip.placementportal.access

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

internal class InstitutionServicePaginationTest {
    @Test
    fun rejectsLimitsOutsideTheGovernedRange() {
        val belowMinimum = assertThrows(InstitutionService.InvalidRequestException::class.java) {
            InstitutionService.validateLimit(0)
        }
        val aboveMaximum = assertThrows(InstitutionService.InvalidRequestException::class.java) {
            InstitutionService.validateLimit(101)
        }

        assertEquals(PlatformError.PAGINATION_INVALID, belowMinimum.error())
        assertEquals(PlatformError.PAGINATION_INVALID, aboveMaximum.error())
    }

    @Test
    fun acceptsGovernedBoundaryLimitsWithoutClamping() {
        assertEquals(1, InstitutionService.validateLimit(1))
        assertEquals(100, InstitutionService.validateLimit(100))
    }
}
