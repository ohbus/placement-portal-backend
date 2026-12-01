package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.GovernedException;
import com.subhrodip.placementportal.errors.ProblemDetails;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ProblemResponsesTest {
    private static final String CORRELATION_ID = "00000000-0000-0000-0000-000000000099";

    @Test
    void buildsCatalogBackedProblemAndPreservesCanonicalCorrelation() {
        MutableHttpResponse<ProblemDetails> response = ProblemResponses.of(ErrorCatalog.ACCESS_DENIED, CORRELATION_ID);

        assertEquals(403, response.getStatus().getCode());
        assertEquals("application/problem+json", response.getContentType().orElseThrow().toString());
        assertEquals(CORRELATION_ID, response.getHeaders().get("X-Correlation-Id"));
        assertEquals(UUID.fromString(CORRELATION_ID), response.body().requestId());
        assertEquals(ErrorCatalog.ACCESS_DENIED.errorName(), response.body().errorName());
    }

    @Test
    void governedExceptionUsesItsCatalogIdentity() {
        MutableHttpResponse<ProblemDetails> response = ProblemResponses.of(
                new GovernedException(ErrorCatalog.REASON_REQUIRED), CORRELATION_ID);

        assertEquals(422, response.getStatus().getCode());
        assertEquals(ErrorCatalog.REASON_REQUIRED.errorName(), response.body().errorName());
    }

    @Test
    void invalidOrMissingCorrelationIdsAreReplacedWithFreshUuid() {
        for (String value : new String[]{null, "", "  ", "not-a-uuid"}) {
            MutableHttpResponse<ProblemDetails> response = ProblemResponses.of(ErrorCatalog.INVALID_TOKEN, value);

            assertNotNull(response.getHeaders().get("X-Correlation-Id"));
            assertEquals(response.body().requestId().toString(), response.getHeaders().get("X-Correlation-Id"));
        }
    }

    @Test
    void parseAcceptsCanonicalUuidAndRejectsNonCanonicalForms() {
        UUID expected = UUID.fromString(CORRELATION_ID);

        assertEquals(expected, ProblemResponses.parse(CORRELATION_ID));
        assertNotNull(ProblemResponses.parse("{" + CORRELATION_ID + "}"));
        assertNotNull(ProblemResponses.parse(null));
    }
}
