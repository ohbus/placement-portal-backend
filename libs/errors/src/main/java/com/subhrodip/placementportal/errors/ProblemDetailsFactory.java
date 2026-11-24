package com.subhrodip.placementportal.errors;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ProblemDetailsFactory {
    private static final String TYPE_BASE = "https://contracts.placementportal.local/errors/";
    private final Clock clock;

    public ProblemDetailsFactory() {
        this(Clock.systemUTC());
    }

    public ProblemDetailsFactory(Clock clock) {
        this.clock = clock;
    }

    public ProblemDetails create(ErrorDefinition definition, UUID requestId) {
        return create(definition, requestId, requestId, null, List.of());
    }

    public ProblemDetails create(GovernedException exception, UUID requestId) {
        return create(exception.definition(), requestId, requestId, null, List.of());
    }

    public ProblemDetails create(
            ErrorDefinition definition,
            UUID requestId,
            UUID correlationId,
            String instance,
            List<ProblemDetails.Violation> violations) {
        if (!ErrorCatalog.contains(definition)) {
            throw new IllegalArgumentException("definition is not catalog-backed");
        }
        return new ProblemDetails(
                TYPE_BASE + definition.errorName(),
                definition.title(),
                definition.httpStatus(),
                definition.safeDetail(),
                instance,
                definition.code(),
                definition.numericCode(),
                definition.errorName(),
                definition.source(),
                requestId,
                Instant.now(clock),
                correlationId == null ? requestId : correlationId,
                definition.messageKey(),
                violations);
    }
}
