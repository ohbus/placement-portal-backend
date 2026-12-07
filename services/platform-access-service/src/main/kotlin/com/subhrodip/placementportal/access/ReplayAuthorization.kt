package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.security.authentication.Authentication
import java.util.UUID

internal class ReplayAuthorization(
    authentication: Authentication,
    authorizationService: AuthorizationService,
    private val reason: String?,
    private val correlationId: UUID?,
    private val traceparent: String?,
) {
    private val principal = authorizationService.principal(authentication)

    fun actorId(): String = principal.subject()!!
    fun reason(): String? = reason
    fun issuer(): String = principal.issuer()!!
    fun subject(): String = principal.subject()!!
    fun correlationId(): UUID? = correlationId
    fun traceparent(): String? = traceparent

    fun requireAuthorized() {
        if (principal.subject().isNullOrBlank()) throw GovernedException(ErrorCatalog.ACCESS_DENIED)
        if (!principal.superAdmin()) throw GovernedException(ErrorCatalog.ACCESS_DENIED)
        if (!principal.mfaRecent()) throw GovernedException(ErrorCatalog.MFA_REQUIRED)
        if (reason.isNullOrBlank()) throw GovernedException(ErrorCatalog.REASON_REQUIRED)
    }

    fun requireAuditable() {
        requireAuthorized()
        if (!hasAuditableContext()) {
            throw GovernedException(ErrorCatalog.ACCESS_DENIED)
        }
    }

    fun hasAuditableContext(): Boolean {
        val subj = principal.subject()!!
        val iss = principal.issuer()
        return !iss.isNullOrBlank() &&
            correlationId != null &&
            (traceparent == null || TRACEPARENT.matches(traceparent)) &&
            subj.length <= 500 &&
            iss.length <= 500 &&
            (reason?.length ?: 0) <= 500
    }

    private companion object {
        val TRACEPARENT = Regex("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")
    }
}
