package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpResponse;

import java.util.UUID;

final class TopologyCommandBoundary {
    private TopologyCommandBoundary() {
    }

    static boolean hasRecentMfa(String mfaAssurance) {
        return "MFA_RECENT".equals(mfaAssurance);
    }

    static HttpResponse<?> invalidMfa(UUID correlationId) {
        return HttpResponse.badRequest()
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(PlatformError.INVALID_REQUEST, correlationId));
    }
}
