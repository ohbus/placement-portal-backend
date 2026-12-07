package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton

@Singleton
class ProblemGovernedExceptionHandler : ExceptionHandler<GovernedException, MutableHttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: GovernedException): MutableHttpResponse<*> =
        ProblemResponses.of(exception, request.headers["X-Correlation-Id"])
}
