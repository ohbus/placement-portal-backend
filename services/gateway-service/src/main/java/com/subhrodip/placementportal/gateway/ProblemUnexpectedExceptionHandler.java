package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public final class ProblemUnexpectedExceptionHandler implements ExceptionHandler<Exception, MutableHttpResponse<?>> {
    private static final Logger LOG = LoggerFactory.getLogger(ProblemUnexpectedExceptionHandler.class);

    @Override
    @SuppressWarnings("rawtypes")
    public MutableHttpResponse<?> handle(HttpRequest request, Exception exception) {
        LOG.error("unhandled request failure errorName={} code={} correlationId={} exceptionType={}",
                ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.errorName(),
                ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.code(),
                request.getHeaders().get("X-Correlation-Id"),
                exception.getClass().getName());
        return ProblemResponses.of(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR,
                request.getHeaders().get("X-Correlation-Id"));
    }
}
