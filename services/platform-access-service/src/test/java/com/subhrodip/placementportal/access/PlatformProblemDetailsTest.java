package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ProblemDetails;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class PlatformProblemDetailsTest {
    @Test
    void preservesProvidedCorrelationId() {
        UUID correlationId = UUID.fromString("00000000-0000-0000-0000-000000000201");

        ProblemDetails problem = PlatformProblemDetails.of(PlatformError.AUTHORIZATION_DENIED, correlationId);

        assertEquals(correlationId, problem.requestId());
        assertEquals(correlationId, problem.correlationId());
    }

    @Test
    void generatesResponseIdentityWhenCorrelationIsUnavailable() {
        ProblemDetails problem = PlatformProblemDetails.of(PlatformError.INVALID_REQUEST, null);

        assertNotNull(problem.requestId());
        assertNotNull(problem.correlationId());
        assertEquals(problem.requestId(), problem.correlationId());
        assertNotEquals(UUID.fromString("00000000-0000-0000-0000-000000000000"), problem.requestId());
    }
}
