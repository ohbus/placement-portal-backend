package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public final class PlatformUnexpectedExceptionHandler implements ExceptionHandler<Exception, HttpResponse<?>> {
    private static final Logger LOG = LoggerFactory.getLogger(PlatformUnexpectedExceptionHandler.class);

    @Override
    @SuppressWarnings("rawtypes")
    public HttpResponse<?> handle(HttpRequest request, Exception exception) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"));
        LOG.error("unhandled request failure errorName={} code={} correlationId={} exceptionType={}",
                ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.errorName(),
                ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.code(), context.correlationId(), exception.getClass().getName());
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        return HttpResponse.status(HttpStatus.valueOf(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.httpStatus()))
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(PlatformError.UNEXPECTED_INTERNAL_ERROR, context.correlationId()));
    }
}
