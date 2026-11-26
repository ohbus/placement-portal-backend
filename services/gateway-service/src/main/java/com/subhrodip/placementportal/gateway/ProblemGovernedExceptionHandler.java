package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

@Singleton
public final class ProblemGovernedExceptionHandler implements ExceptionHandler<GovernedException, MutableHttpResponse<?>> {
    @Override
    @SuppressWarnings("rawtypes")
    public MutableHttpResponse<?> handle(HttpRequest request, GovernedException exception) {
        return ProblemResponses.of(exception, request.getHeaders().get("X-Correlation-Id"));
    }
}
