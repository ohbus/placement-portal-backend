package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorDefinition;
import com.subhrodip.placementportal.errors.GovernedException;
import com.subhrodip.placementportal.errors.ProblemDetails;
import com.subhrodip.placementportal.errors.ProblemDetailsFactory;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.HttpStatus;

import java.util.UUID;

final class ProblemResponses {
    private static final ProblemDetailsFactory FACTORY = new ProblemDetailsFactory();

    private ProblemResponses() {
    }

    static MutableHttpResponse<ProblemDetails> of(ErrorDefinition definition, String correlationId) {
        UUID requestId = parse(correlationId);
        return HttpResponse.status(HttpStatus.valueOf(definition.httpStatus()))
                .contentType("application/problem+json")
                .header("X-Correlation-Id", requestId.toString())
                .body(FACTORY.create(definition, requestId));
    }

    static MutableHttpResponse<ProblemDetails> of(GovernedException exception, String correlationId) {
        return of(exception.definition(), correlationId);
    }

    static UUID parse(String value) {
        if (value == null || value.isBlank()) {
            return UUID.randomUUID();
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return UUID.randomUUID();
        }
    }
}
