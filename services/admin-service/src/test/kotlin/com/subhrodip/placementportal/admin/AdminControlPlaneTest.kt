package com.subhrodip.placementportal.admin

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

internal class AdminControlPlaneTest {
    private val operations = AdminOperationsController(
        AdminAuthorization("authenticator-backed"),
        null,
    )

    @Test
    fun healthRequiresProviderReason() {
        val controller = AdminControlPlaneController(AdminAuthorization("authenticator-backed"))
        val authentication = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "recent", "mfa_assurance_source" to "authenticator-backed"),
        )
        assertEquals(
            HttpStatus.OK,
            controller.health(
                HttpRequest.GET<Any>("/").header("X-Access-Reason", "synthetic health review"),
                authentication,
            ).status,
        )
        assertEquals(HttpStatus.FORBIDDEN, controller.health(HttpRequest.GET<Any>("/"), authentication).status)
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.health(
                HttpRequest.GET<Any>("/"),
                Authentication.build("provider", listOf("student"), emptyMap()),
            ).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.health(
                HttpRequest.GET<Any>("/").header("X-Access-Reason", "synthetic health review"),
                Authentication.build(
                    "provider",
                    listOf("platform-super-admin"),
                    mapOf("mfa_assurance" to "MFA_STALE"),
                ),
            ).status,
        )
    }

    @Test
    fun authorizedProviderReceivesControlPlaneResponses() {
        val controller = AdminControlPlaneController(AdminAuthorization("authenticator-backed"))
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "recent", "mfa_assurance_source" to "authenticator-backed"),
        )
        val request = HttpRequest.GET<Any>("/").header("X-Access-Reason", "synthetic review")
        assertEquals(mapOf("issuer" to "UNKNOWN", "status" to "UNAVAILABLE"), controller.idp(request, provider).body())
        assertEquals(
            mapOf("status" to "UP", "source" to "local-control-plane", "mfaAssurance" to "MFA_RECENT"),
            controller.health(request, provider).body(),
        )
        assertEquals(
            mapOf("status" to "UNKNOWN", "dlq" to "operator-check-required"),
            controller.kafka(request, provider).body(),
        )
        val degraded = AdminControlPlaneController(AdminAuthorization("authenticator-backed"), "down")
        assertEquals(mapOf("status" to "DOWN", "dlq" to "UNAVAILABLE"), degraded.kafka(request, provider).body())
        val untrusted = AdminControlPlaneController(AdminAuthorization("authenticator-backed"), "secret-token")
        assertEquals(
            mapOf("status" to "UNKNOWN", "dlq" to "operator-check-required"),
            untrusted.kafka(request, provider).body(),
        )
        val configured = AdminControlPlaneController(AdminAuthorization("authenticator-backed"), " up ")
        assertEquals(mapOf("status" to "UP", "dlq" to "READY"), configured.kafka(request, provider).body())
        val absent = AdminControlPlaneController(AdminAuthorization("authenticator-backed"), null)
        assertEquals(
            mapOf("status" to "UNKNOWN", "dlq" to "operator-check-required"),
            absent.kafka(request, provider).body(),
        )
        assertEquals(
            mapOf("status" to "STALE", "scope" to "visible-institution"),
            controller.kpis(request, provider).body(),
        )
        assertEquals(
            mapOf("grafanaPath" to "/grafana", "scope" to "visible-institution"),
            controller.dashboards(request, provider).body(),
        )
        val institution = UUID.randomUUID()
        assertEquals(mapOf("scope" to institution.toString()), controller.scope(request, provider, institution).body())
        assertEquals(HttpStatus.FORBIDDEN, controller.scope(request, null, institution).status)
    }

    @Test
    fun idpMetadataIsValidatedAndNeverExposesPlaceholders() {
        val configured = AdminControlPlaneController(
            AdminAuthorization("authenticator-backed"),
            "UNKNOWN",
            " https://idp.example.test/realms/placement ",
        )
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "recent", "mfa_assurance_source" to "authenticator-backed"),
        )
        val request = HttpRequest.GET<Any>("/").header("X-Access-Reason", "synthetic idp review")
        assertEquals(
            mapOf("issuer" to "https://idp.example.test/realms/placement", "status" to "CONFIGURED"),
            configured.idp(request, provider).body(),
        )

        val malformed = AdminControlPlaneController(AdminAuthorization("authenticator-backed"), "UNKNOWN", "\${KEYCLOAK_ISSUER}")
        assertEquals(mapOf("issuer" to "UNKNOWN", "status" to "UNAVAILABLE"), malformed.idp(request, provider).body())

        for (invalidIssuer in listOf(
            " ",
            "not a uri",
            "ftp://idp.example.test",
            "https:///missing-host",
            "https://synthetic-user@idp.example.test",
            "https://idp.example.test?param=synthetic",
            "https://idp.example.test#synthetic",
        )) {
            val invalid = AdminControlPlaneController(AdminAuthorization("authenticator-backed"), "UNKNOWN", invalidIssuer)
            assertEquals(mapOf("issuer" to "UNKNOWN", "status" to "UNAVAILABLE"), invalid.idp(request, provider).body())
        }
    }

    @Test
    fun idpMetadataUsesTheJwtVerificationIssuer() {
        val issuer = "http://localhost:8180/realms/synthetic-admin"
        ApplicationContext.builder()
            .enableDefaultPropertySources(false)
            .properties(
                mapOf(
                    "micronaut.security.token.jwt.claims-validators.issuer" to issuer,
                    "placementportal.security.mfa-assurance-source" to "authenticator-backed",
                ),
            )
            .start()
            .use { context ->
                val controller = context.getBean(AdminControlPlaneController::class.java)
                val provider = Authentication.build(
                    "provider",
                    listOf("platform-super-admin"),
                    mapOf("mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "authenticator-backed"),
                )
                val request = HttpRequest.GET<Any>("/").header("X-Access-Reason", "synthetic idp review")
                assertEquals(mapOf("issuer" to issuer, "status" to "CONFIGURED"), controller.idp(request, provider).body())
            }
    }

    @Test
    fun auditWindowAndReplayFailClosed() {
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "recent", "mfa_assurance_source" to "authenticator-backed"),
        )
        val request = HttpRequest.GET<Any>("/").header("X-Access-Reason", "synthetic audit review")
        val from = Instant.parse("2026-01-01T00:00:00Z").toString()
        val to = Instant.parse("2026-01-02T00:00:00Z").toString()
        assertEquals(HttpStatus.OK, operations.audit(request, provider, from, to, 100).status)
        assertEquals(
            HttpStatus.BAD_REQUEST,
            operations.audit(request, provider, from, Instant.parse("2026-03-01T00:00:00Z").toString(), 100).status,
        )
        val replayRequest = HttpRequest.POST(
            "/",
            mapOf("dlqRecordId" to UUID.randomUUID().toString(), "scope" to "GLOBAL_PROVIDER"),
        )
            .header("X-Access-Reason", "synthetic replay review")
            .header("Idempotency-Key", "replay-0001")
            .header("X-Correlation-Id", UUID.randomUUID().toString())
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.replay(
                HttpRequest.POST("/", mapOf("eventId" to "event")),
                provider,
                mapOf("eventId" to "event"),
            ).status,
        )
        assertEquals(HttpStatus.FORBIDDEN, operations.replay(replayRequest, provider, emptyMap()).status)
        assertEquals(HttpStatus.FORBIDDEN, operations.replay(replayRequest, provider, null).status)
        assertEquals(HttpStatus.FORBIDDEN, operations.audit(HttpRequest.GET<Any>("/"), provider, from, to, 100).status)
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.audit(HttpRequest.GET<Any>("/").header("X-Access-Reason", "x".repeat(501)), provider, from, to, 100).status,
        )
        assertEquals(
            HttpStatus.BAD_REQUEST,
            operations.audit(
                HttpRequest.GET<Any>("/")
                    .header("X-Access-Reason", "synthetic audit review")
                    .header("X-Correlation-Id", "invalid"),
                provider,
                from,
                to,
                100,
            ).status,
        )
        assertEquals(HttpStatus.BAD_REQUEST, operations.audit(request, provider, "invalid", to, 100).status)
        assertEquals(HttpStatus.BAD_REQUEST, operations.audit(request, provider, from, to, 101).status)
        assertEquals(HttpStatus.BAD_REQUEST, operations.audit(request, provider, from, to, null).status)
    }

    @Test
    fun auditScopeIsExplicitAndInstitutionBound() {
        val institution = UUID.randomUUID()
        val operator = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("institution_id" to institution.toString(), "mfa_assurance" to "recent"),
        )
        val request = HttpRequest.GET<Any>("/").header("X-Access-Reason", "synthetic audit review")
        val from = "2026-01-01T00:00:00Z"
        val to = "2026-01-02T00:00:00Z"
        assertEquals(HttpStatus.OK, operations.audit(request, operator, from, to, 10, "INSTITUTION", institution).status)
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.audit(request, operator, from, to, 10, "INSTITUTION", UUID.randomUUID()).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.audit(request, operator, from, to, 10, "GLOBAL_PROVIDER", null).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.audit(request, operator, from, to, 10, "GLOBAL_PROVIDER", institution).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.audit(request, operator, from, to, 10, "INSTITUTION", null).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.audit(request, operator, from, to, 10, "INVALID", null).status,
        )
    }

    @Test
    fun auditSearchForwardsBoundedFiltersAndFailsClosedWhenDependencyIsUnavailable() {
        val institution = UUID.randomUUID()
        val target = UUID.randomUUID()
        val eventCorrelation = UUID.randomUUID()
        val client = AuditSearchClient { _, _, _, _, _, _, scope, institutionId, action, actor, requestedTarget, outcome, requestedCorrelation, cursor ->
            assertEquals("INSTITUTION", scope)
            assertEquals(institution, institutionId)
            assertEquals("registration", action)
            assertEquals("student-1", actor)
            assertEquals(target, requestedTarget)
            assertEquals("SUCCESS", outcome)
            assertEquals(eventCorrelation, requestedCorrelation)
            assertEquals("cursor-1", cursor)
            mapOf("scope" to scope, "items" to listOf(mapOf("action" to action)), "nextCursor" to "cursor-2")
        }
        val operator = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("institution_id" to institution.toString(), "mfa_assurance" to "recent"),
        )
        val bounded = AdminOperationsController(AdminAuthorization("authenticator-backed"), null, client)
        val request = HttpRequest.GET<Any>("/")
            .header("Authorization", "Bearer synthetic")
            .header("X-Access-Reason", "synthetic audit review")
            .header("X-Correlation-Id", UUID.randomUUID().toString())
        val response: HttpResponse<Map<String, Any?>> = bounded.audit(
            request,
            operator,
            "2026-01-01T00:00:00Z",
            "2026-01-02T00:00:00Z",
            10,
            "INSTITUTION",
            institution,
            "registration",
            "student-1",
            target,
            "SUCCESS",
            eventCorrelation,
            "cursor-1",
        )
        assertEquals(HttpStatus.OK, response.status)
        assertEquals(1, (response.body()?.get("items") as List<*>).size)
        val unavailable = AuditSearchClient { _, _, _, _, _, _, _, _, _, _, _, _, _, _ ->
            throw HttpAuditSearchClient.AuditSearchUnavailable("synthetic dependency outage")
        }
        val degraded = AdminOperationsController(AdminAuthorization("authenticator-backed"), null, unavailable)
        assertEquals(
            HttpStatus.SERVICE_UNAVAILABLE,
            degraded.audit(
                request,
                operator,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                10,
                "INSTITUTION",
                institution,
            ).status,
        )
    }

    @Test
    fun replayValidatesContractIdentifiersAndCorrelation() {
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://synthetic.example.test",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "authenticator-backed",
            ),
        )
        val base = HttpRequest.POST("/", emptyMap<String, Any>())
            .header("X-Access-Reason", "synthetic replay review")
            .header("Idempotency-Key", "replay-0003")
        assertEquals(
            HttpStatus.BAD_REQUEST,
            operations.replay(base, provider, mapOf("dlqRecordId" to "invalid", "scope" to "GLOBAL_PROVIDER")).status,
        )
        assertEquals(
            HttpStatus.BAD_REQUEST,
            operations.replay(base, provider, mapOf("dlqRecordId" to "1-1-1-1-1", "scope" to "GLOBAL_PROVIDER")).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.replay(
                base,
                provider,
                mapOf(
                    "dlqRecordId" to UUID.randomUUID().toString(),
                    "scope" to "GLOBAL_PROVIDER",
                    "institutionId" to "invalid",
                ),
            ).status,
        )
        val invalidCorrelation = HttpRequest.POST("/", emptyMap<String, Any>())
            .header("X-Access-Reason", "synthetic replay review")
            .header("Idempotency-Key", "replay-0003")
            .header("X-Correlation-Id", "invalid")
        assertEquals(
            HttpStatus.BAD_REQUEST,
            operations.replay(
                invalidCorrelation,
                provider,
                mapOf("dlqRecordId" to UUID.randomUUID().toString(), "scope" to "GLOBAL_PROVIDER"),
            ).status,
        )
        val invalidTraceparent = HttpRequest.POST("/", emptyMap<String, Any>())
            .header("X-Access-Reason", "synthetic replay review")
            .header("Idempotency-Key", "replay-0004")
            .header("traceparent", "invalid")
        assertEquals(
            HttpStatus.BAD_REQUEST,
            operations.replay(
                invalidTraceparent,
                provider,
                mapOf("dlqRecordId" to UUID.randomUUID().toString(), "scope" to "GLOBAL_PROVIDER"),
            ).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            operations.replay(
                base,
                provider,
                mapOf(
                    "dlqRecordId" to UUID.randomUUID().toString(),
                    "scope" to "INSTITUTION",
                    "institutionId" to UUID.randomUUID().toString(),
                ),
            ).status,
        )
    }

    @Test
    fun replayReturnsServiceUnavailableWhenStoreIsNull() {
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://synthetic.example.test",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "authenticator-backed",
            ),
        )
        val correlationId = UUID.randomUUID().toString()
        val request = HttpRequest.POST("/", emptyMap<String, Any>())
            .header("X-Access-Reason", "synthetic replay review")
            .header("Idempotency-Key", "replay-0005")
            .header("X-Correlation-Id", correlationId)
        val response = operations.replay(
            request,
            provider,
            mapOf("dlqRecordId" to UUID.randomUUID().toString(), "scope" to "GLOBAL_PROVIDER"),
        )
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.status)
        assertEquals(correlationId, response.header("X-Correlation-Id"))
    }
}
