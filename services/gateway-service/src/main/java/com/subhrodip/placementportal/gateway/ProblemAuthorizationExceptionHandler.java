package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import io.micronaut.security.authentication.AuthorizationException;
import io.micronaut.security.authentication.DefaultAuthorizationExceptionHandler;
import jakarta.inject.Singleton;

@Singleton
@Replaces(DefaultAuthorizationExceptionHandler.class)
public final class ProblemAuthorizationExceptionHandler implements ExceptionHandler<AuthorizationException, MutableHttpResponse<?>> {
    @Override
    @SuppressWarnings("rawtypes")
    public MutableHttpResponse<?> handle(HttpRequest request, AuthorizationException exception) {
        boolean tokenWasPresented = request.getHeaders().get("Authorization") != null;
        return ProblemResponses.of(exception.isForbidden() ? ErrorCatalog.ACCESS_DENIED
                        : tokenWasPresented ? ErrorCatalog.INVALID_TOKEN : ErrorCatalog.AUTHENTICATION_REQUIRED,
                request.getHeaders().get("X-Correlation-Id"));
    }
}
