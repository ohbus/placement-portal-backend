package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.ErrorCatalog
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory

@Singleton
class PlatformUnexpectedExceptionHandler : ExceptionHandler<Exception, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: Exception): HttpResponse<*> {
        val context = PlatformContextValidator.validate(
            request.headers["X-Correlation-Id"],
            request.headers["traceparent"]
        )
        LOG.error(
            "unhandled request failure errorName={} code={} correlationId={} exceptionType={}",
            ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.errorName(),
            ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.code(),
            context.correlationId,
            exception.javaClass.name
        )
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        return HttpResponse.status<Any>(HttpStatus.valueOf(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR.httpStatus()))
            .contentType("application/problem+json")
            .body(PlatformProblemDetails.of(PlatformError.UNEXPECTED_INTERNAL_ERROR, context.correlationId))
    }

    companion object {
        private val LOG = LoggerFactory.getLogger(PlatformUnexpectedExceptionHandler::class.java)
    }
}
