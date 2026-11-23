package com.subhrodip.placementportal.gateway;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor;
import io.micronaut.security.authentication.AuthenticationException;
import io.micronaut.security.authentication.AuthenticationExceptionHandler;
import jakarta.inject.Singleton;

import java.util.UUID;

@Singleton
@Replaces(AuthenticationExceptionHandler.class)
public final class ProblemAuthenticationExceptionHandler extends AuthenticationExceptionHandler {
    public ProblemAuthenticationExceptionHandler(ErrorResponseProcessor<?> errorResponseProcessor) {
        super(errorResponseProcessor);
    }

    @Override
    @SuppressWarnings("rawtypes")
    public MutableHttpResponse<?> handle(HttpRequest request, AuthenticationException exception) {
        return problem(request, HttpStatus.UNAUTHORIZED, "authentication failed");
    }

    static MutableHttpResponse<?> problem(HttpRequest<?> request, HttpStatus status, String detail) {
        String correlationId = request.getHeaders().get("X-Correlation-Id");
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }
        return HttpResponse.status(status)
                .contentType("application/problem+json")
                .header("X-Correlation-Id", correlationId)
                .body(ProblemDetails.of(status, detail, correlationId));
    }
}
