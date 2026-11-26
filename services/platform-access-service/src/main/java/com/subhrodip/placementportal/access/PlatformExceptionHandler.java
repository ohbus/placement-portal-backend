package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

import java.util.UUID;

@Singleton
public final class PlatformExceptionHandler implements ExceptionHandler<PlatformException, HttpResponse<?>> {
    @Override
    @SuppressWarnings("rawtypes")
    public HttpResponse<?> handle(HttpRequest request, PlatformException exception) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"));
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        UUID correlationId = context.correlationId();
        return HttpResponse.status(exception.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(exception.error(), correlationId));
    }
}
