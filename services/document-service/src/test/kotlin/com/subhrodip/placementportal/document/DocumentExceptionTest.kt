package com.subhrodip.placementportal.document

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class DocumentExceptionTest {
    @Test
    fun codeIsStableForProblemMapping() {
        val exception = DocumentException(DocumentException.Code.CHECKSUM_MISMATCH)

        assertEquals(DocumentException.Code.CHECKSUM_MISMATCH, exception.code())
        assertEquals("CHECKSUM_MISMATCH", exception.message)
    }
}
