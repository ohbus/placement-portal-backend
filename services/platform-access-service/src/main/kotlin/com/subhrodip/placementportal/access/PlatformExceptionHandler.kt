package com.subhrodip.placementportal.access

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton

@Singleton
class PlatformExceptionHandler : ExceptionHandler<PlatformException, HttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: PlatformException): HttpResponse<*> {
        val context = PlatformContextValidator.validate(
            request.headers["X-Correlation-Id"], request.headers["traceparent"],
        )
        if (!context.valid()) return PlatformContextValidator.malformed(context)
        return HttpResponse.status<Any>(exception.error().status())
            .contentType("application/problem+json")
            .body(PlatformProblemDetails.of(exception.error(), context.correlationId))
    }
}
