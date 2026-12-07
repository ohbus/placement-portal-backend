package com.subhrodip.placementportal.admin

import io.micronaut.context.annotation.Value
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.QueryValue
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import jakarta.inject.Inject
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.UUID

@Controller("/api/v1/admin/control-plane")
@Secured(SecurityRule.IS_AUTHENTICATED)
class AdminControlPlaneController @Inject constructor(
    private val authorization: AdminAuthorization,
    @Value("\${KAFKA_STATUS:UNKNOWN}") kafkaStatus: String? = "UNKNOWN",
    @Value("\${micronaut.security.token.jwt.claims-validators.issuer:}") idpIssuer: String = "",
) {
    private val kafkaStatus: String = normalizeKafkaStatus(kafkaStatus)
    private val idpIssuer: String = normalizeIdpIssuer(idpIssuer)

    internal constructor(authorization: AdminAuthorization, kafkaStatus: String?) : this(authorization, kafkaStatus, "")

    @Get("/scope")
    fun scope(request: HttpRequest<*>, authentication: Authentication?, @Nullable @QueryValue("institutionId") institutionId: UUID?): HttpResponse<Map<String, String>> {
        val scope = authorization.visibleScope(authentication, institutionId)
        return if (scope == "DENIED") HttpResponse.status(HttpStatus.FORBIDDEN) else HttpResponse.ok(mapOf("scope" to scope))
    }

    @Get("/idp")
    fun idp(request: HttpRequest<*>, authentication: Authentication?): HttpResponse<Map<String, String>> {
        val status = if (idpIssuer == "UNKNOWN") "UNAVAILABLE" else "CONFIGURED"
        return read(authentication, request, mapOf("issuer" to idpIssuer, "status" to status))
    }

    @Get("/health")
    fun health(request: HttpRequest<*>, authentication: Authentication?): HttpResponse<Map<String, String>> =
        read(authentication, request, mapOf("status" to "UP", "source" to "local-control-plane", "mfaAssurance" to authorization.mfaAssurance(authentication)))

    @Get("/kafka")
    fun kafka(request: HttpRequest<*>, authentication: Authentication?): HttpResponse<Map<String, String>> {
        val dlq = when (kafkaStatus) { "UP" -> "READY"; "DOWN" -> "UNAVAILABLE"; else -> "operator-check-required" }
        return read(authentication, request, mapOf("status" to kafkaStatus, "dlq" to dlq))
    }

    @Get("/kpis")
    fun kpis(request: HttpRequest<*>, authentication: Authentication?) = read(authentication, request, mapOf("status" to "STALE", "scope" to "visible-institution"))

    @Get("/dashboards")
    fun dashboards(request: HttpRequest<*>, authentication: Authentication?) = read(authentication, request, mapOf("grafanaPath" to "/grafana", "scope" to "visible-institution"))

    private fun read(authentication: Authentication?, request: HttpRequest<*>, body: Map<String, String>): HttpResponse<Map<String, String>> =
        if (authorization.canRead(authentication, null, request.headers["X-Access-Reason"])) HttpResponse.ok(body) else HttpResponse.status(HttpStatus.FORBIDDEN)

    companion object {
        private fun normalizeKafkaStatus(status: String?): String = status?.trim()?.uppercase(Locale.ROOT)?.let { if (it == "UP" || it == "DOWN") it else "UNKNOWN" } ?: "UNKNOWN"
        private fun normalizeIdpIssuer(issuer: String?): String {
            if (issuer.isNullOrBlank() || issuer.contains("\${")) return "UNKNOWN"
            return try { URI(issuer.trim()).let { if (it.host != null && (it.scheme.equals("http", true) || it.scheme.equals("https", true)) && it.rawUserInfo == null && it.rawQuery == null && it.rawFragment == null) it.toString() else "UNKNOWN" } } catch (_: URISyntaxException) { "UNKNOWN" }
        }
    }
}
