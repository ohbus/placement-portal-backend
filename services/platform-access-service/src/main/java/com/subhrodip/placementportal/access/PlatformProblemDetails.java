package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ProblemDetails;
import com.subhrodip.placementportal.errors.ProblemDetailsFactory;

import java.util.UUID;

/** Compatibility facade for controllers while the shared problem model owns the wire shape. */
final class PlatformProblemDetails {
    private static final ProblemDetailsFactory FACTORY = new ProblemDetailsFactory();

    private PlatformProblemDetails() {
    }

    static ProblemDetails of(PlatformError error, UUID correlationId) {
        if (correlationId != null) {
            return FACTORY.create(error.definition(), correlationId);
        }
        // RFC 9457 v1 requires requestId/correlationId; this identifier is response-only.
        return FACTORY.create(error.definition(), UUID.randomUUID());
    }
}
