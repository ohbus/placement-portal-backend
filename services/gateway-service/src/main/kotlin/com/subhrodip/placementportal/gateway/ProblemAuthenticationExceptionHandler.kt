package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import io.micronaut.context.annotation.Replaces
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor
import io.micronaut.security.authentication.AuthenticationException
import io.micronaut.security.authentication.AuthenticationExceptionHandler
import jakarta.inject.Singleton

@Singleton
@Replaces(AuthenticationExceptionHandler::class)
class ProblemAuthenticationExceptionHandler(errorResponseProcessor: ErrorResponseProcessor<*>) :
    AuthenticationExceptionHandler(errorResponseProcessor) {
    override fun handle(request: HttpRequest<*>, exception: AuthenticationException): MutableHttpResponse<*> =
        ProblemResponses.of(ErrorCatalog.INVALID_TOKEN, request.headers["X-Correlation-Id"])
}
