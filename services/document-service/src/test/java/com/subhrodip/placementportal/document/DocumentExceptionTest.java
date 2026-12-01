package com.subhrodip.placementportal.document;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class DocumentExceptionTest {
    @Test
    void codeIsStableForProblemMapping() {
        DocumentException exception = new DocumentException(DocumentException.Code.CHECKSUM_MISMATCH);

        assertEquals(DocumentException.Code.CHECKSUM_MISMATCH, exception.code());
        assertEquals("CHECKSUM_MISMATCH", exception.getMessage());
    }
}
