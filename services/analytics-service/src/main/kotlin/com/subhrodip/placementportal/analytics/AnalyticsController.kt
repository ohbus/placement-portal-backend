package com.subhrodip.placementportal.analytics

import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.*
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Controller("/api/v1/analytics")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class AnalyticsController(
    private val service: AnalyticsProjectionService,
    @Value("\${micronaut.security.token.jwt.claims-validators.issuer:}") private val issuer: String,
    @Value("\${micronaut.security.token.jwt.claims-validators.audience:}") private val audience: String,
    @Value("\${placementportal.security.mfa-assurance-source:}") private val mfaSource: String,
) {
    @Post("/events")
    fun ingest(@Body event: ProjectionEvent, authentication: Authentication?, @Header("X-Access-Reason") reason: String?): HttpResponse<AnalyticsProjectionService.ProjectionResult> =
        HttpResponse.accepted<AnalyticsProjectionService.ProjectionResult>().body(service.accept(event, scope(authentication, reason)))

    @Post("/rebuild")
    fun rebuild(@Body command: RebuildCommand, authentication: Authentication?, @Header("X-Access-Reason") reason: String?): HttpResponse<Map<String, String>> {
        val scope = scope(authentication, reason)
        service.rebuild(command.institutionId, scope, command.history)
        return HttpResponse.accepted<Map<String, String>>().body(mapOf("status" to "REBUILT"))
    }

    @Post("/replay")
    fun replay(@Body event: ProjectionEvent, authentication: Authentication?, @Header("X-Access-Reason") reason: String?): HttpResponse<AnalyticsProjectionService.ProjectionResult> =
        HttpResponse.accepted<AnalyticsProjectionService.ProjectionResult>().body(service.replay(event, scope(authentication, reason)))

    @Get("/kpis/{kpiId}/{institutionId}")
    fun query(@PathVariable kpiId: String, @PathVariable institutionId: UUID, authentication: Authentication?, @Header("X-Access-Reason") reason: String?): KpiSnapshot =
        service.query(kpiId, institutionId, scope(authentication, reason))

    private fun scope(authentication: Authentication?, reason: String?): AnalyticsScope {
        if (authentication == null || authentication.name.isNullOrBlank()) throw AnalyticsException("authentication required")
        val attributes = authentication.attributes
        val roles = authentication.roles.toSet()
        val global = roles.contains("platform-super-admin") || roles.contains("provider-super-admin")
        val rawInstitutionId = attributes["institution_id"]
        val institutionId = parseUuid(rawInstitutionId)
        if ((!global && institutionId == null) || (rawInstitutionId != null && institutionId == null)) {
            throw AnalyticsException("institution scope denied")
        }
        val tokenIssuer = text(attributes["iss"])
        val assurance = text(attributes["mfa_assurance"])
        val assuranceSource = text(attributes["mfa_assurance_source"])
        val tokenAudience = attributes["aud"]
        val audienceMatches = audience.isNotBlank() && (audience == tokenAudience || tokenAudience is Iterable<*> && tokenAudience.any { it == audience })
        if (issuer.isBlank() || issuer != tokenIssuer || !audienceMatches || mfaSource.isBlank() || mfaSource != assuranceSource) {
            throw AnalyticsException("untrusted authorization claims")
        }
        return AnalyticsScope(issuer, authentication.name, institutionId, global, assurance, assuranceSource, reason, roles)
    }

    private fun parseUuid(raw: Any?): UUID? = when (raw) {
        is UUID -> raw
        null -> null
        else -> runCatching { UUID.fromString(raw.toString()) }.getOrNull()
    }

    private fun text(raw: Any?) = raw?.toString() ?: ""

    @Serdeable
    data class RebuildCommand(val institutionId: UUID, val history: List<ProjectionEvent>)
}
