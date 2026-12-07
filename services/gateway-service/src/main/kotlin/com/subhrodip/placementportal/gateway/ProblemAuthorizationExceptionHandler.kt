package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import io.micronaut.context.annotation.Replaces
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.server.exceptions.ExceptionHandler
import io.micronaut.security.authentication.AuthorizationException
import io.micronaut.security.authentication.DefaultAuthorizationExceptionHandler
import jakarta.inject.Singleton

@Singleton
@Replaces(DefaultAuthorizationExceptionHandler::class)
class ProblemAuthorizationExceptionHandler : ExceptionHandler<AuthorizationException, MutableHttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: AuthorizationException): MutableHttpResponse<*> {
        val tokenWasPresented = request.headers["Authorization"] != null
        val definition = if (exception.isForbidden) ErrorCatalog.ACCESS_DENIED
        else if (tokenWasPresented) ErrorCatalog.INVALID_TOKEN else ErrorCatalog.AUTHENTICATION_REQUIRED
        return ProblemResponses.of(definition, request.headers["X-Correlation-Id"])
    }
}
