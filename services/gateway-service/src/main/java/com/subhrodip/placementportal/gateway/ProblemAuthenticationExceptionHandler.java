package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor;
import io.micronaut.security.authentication.AuthenticationException;
import io.micronaut.security.authentication.AuthenticationExceptionHandler;
import jakarta.inject.Singleton;


@Singleton
@Replaces(AuthenticationExceptionHandler.class)
public final class ProblemAuthenticationExceptionHandler extends AuthenticationExceptionHandler {
    public ProblemAuthenticationExceptionHandler(ErrorResponseProcessor<?> errorResponseProcessor) {
        super(errorResponseProcessor);
    }

    @Override
    @SuppressWarnings("rawtypes")
    public MutableHttpResponse<?> handle(HttpRequest request, AuthenticationException exception) {
        return ProblemResponses.of(ErrorCatalog.INVALID_TOKEN, request.getHeaders().get("X-Correlation-Id"));
    }

}
