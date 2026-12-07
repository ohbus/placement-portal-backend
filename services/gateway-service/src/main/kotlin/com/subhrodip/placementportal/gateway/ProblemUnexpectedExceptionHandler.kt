package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

@Singleton
class ProblemUnexpectedExceptionHandler : ExceptionHandler<Exception, MutableHttpResponse<*>> {
    private val log = LoggerFactory.getLogger(ProblemUnexpectedExceptionHandler::class.java)

    override fun handle(request: HttpRequest<*>, exception: Exception): MutableHttpResponse<*> {
        log.error(
            "unhandled request failure errorName={} code={} correlationId={} exceptionType={}",
            ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.errorName(),
            ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.code(),
            request.headers["X-Correlation-Id"],
            exception::class.java.name,
        )
        return ProblemResponses.of(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR, request.headers["X-Correlation-Id"])
    }
}
