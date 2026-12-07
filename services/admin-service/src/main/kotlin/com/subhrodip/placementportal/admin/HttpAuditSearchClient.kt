package com.subhrodip.placementportal.admin

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Value
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID

@Singleton
internal class HttpAuditSearchClient internal constructor(
    private val endpoint: URI,
    private val objectMapper: ObjectMapper,
    private val client: HttpClient,
) : AuditSearchClient {
    @Inject
    constructor(@Value("\${placementportal.audit-service-url:http://localhost:8088}") endpoint: String) : this(
        URI.create(endpoint),
        ObjectMapper(),
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
    )

    override fun search(bearer: String?, reason: String?, correlation: String?, from: String?, to: String?, limit: Int, scope: String, institutionId: UUID?, action: String?, actor: String?, target: UUID?, outcome: String?, eventCorrelation: UUID?, cursor: String?): Map<String, Any?> {
        val query = StringBuilder("scope=").append(encode(scope)).append("&from=").append(encode(from)).append("&to=").append(encode(to)).append("&limit=").append(limit)
        institutionId?.let { query.append("&institutionId=").append(encode(it.toString())) }
        append(query, "action", action); append(query, "actor", actor); append(query, "target", target?.toString()); append(query, "outcome", outcome); append(query, "correlation", eventCorrelation?.toString()); append(query, "cursor", cursor)
        val targetUri = URI.create(endpoint.toString().removeSuffix("/") + "/api/v1/audit/admin/events?" + query)
        if (bearer == null || !bearer.startsWith("Bearer ") || reason.isNullOrBlank()) throw AuditSearchUnavailable("audit search credentials are missing")
        val builder = HttpRequest.newBuilder(targetUri).timeout(Duration.ofSeconds(5)).header("Authorization", bearer).header("X-Access-Reason", reason).GET()
        if (correlation != null) builder.header("X-Correlation-Id", correlation)
        return try {
            val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) throw AuditSearchUnavailable("audit search dependency returned ${response.statusCode()}")
            val parsed: Map<String, Any?>? = objectMapper.readValue(response.body(), object : TypeReference<Map<String, Any?>?>() {})
            if (parsed == null || parsed["items"] !is List<*>) throw AuditSearchUnavailable("audit search response is invalid")
            parsed.toMap()
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt(); throw AuditSearchUnavailable("audit search dependency is unavailable", failure)
        } catch (failure: IOException) {
            throw AuditSearchUnavailable("audit search dependency is unavailable", failure)
        }
    }

    private fun append(query: StringBuilder, name: String, value: String?) { if (!value.isNullOrBlank()) query.append('&').append(name).append('=').append(encode(value)) }
    private fun encode(value: String?) = URLEncoder.encode(value ?: "", StandardCharsets.UTF_8)

    internal class AuditSearchUnavailable(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
}
