package com.subhrodip.placementportal.admin;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdminControlPlaneTest {
    private final AdminOperationsController operations = new AdminOperationsController(
            new AdminAuthorization("authenticator-backed"), null);

    @Test
    void healthRequiresProviderReason() {
        AdminControlPlaneController controller = new AdminControlPlaneController(new AdminAuthorization());
        Authentication authentication = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        assertEquals(HttpStatus.OK, controller.health(HttpRequest.GET("/")
                .header("X-Access-Reason", "synthetic health review"), authentication).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.health(HttpRequest.GET("/"), authentication).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.health(HttpRequest.GET("/"),
                Authentication.build("provider", List.of("student"), Map.of())).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.health(HttpRequest.GET("/")
                .header("X-Access-Reason", "synthetic health review"),
                Authentication.build("provider", List.of("platform-super-admin"),
                        Map.of("mfa_assurance", "MFA_STALE"))).getStatus());
    }
    @Test
    void authorizedProviderReceivesControlPlaneResponses() {
        AdminControlPlaneController controller = new AdminControlPlaneController(new AdminAuthorization());
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic review");
        assertEquals(Map.of("issuer", "UNKNOWN", "status", "UNAVAILABLE"),
                controller.idp(request, provider).body());
        assertEquals(Map.of("status", "UP", "source", "local-control-plane", "mfaAssurance", "MFA_RECENT"),
                controller.health(request, provider).body());
        assertEquals(Map.of("status", "UNKNOWN", "dlq", "operator-check-required"),
                controller.kafka(request, provider).body());
        AdminControlPlaneController degraded = new AdminControlPlaneController(new AdminAuthorization(), "down");
        assertEquals(Map.of("status", "DOWN", "dlq", "UNAVAILABLE"),
                degraded.kafka(request, provider).body());
        AdminControlPlaneController untrusted = new AdminControlPlaneController(new AdminAuthorization(), "secret-token");
        assertEquals(Map.of("status", "UNKNOWN", "dlq", "operator-check-required"),
                untrusted.kafka(request, provider).body());
        AdminControlPlaneController configured = new AdminControlPlaneController(new AdminAuthorization(), " up ");
        assertEquals(Map.of("status", "UP", "dlq", "READY"), configured.kafka(request, provider).body());
        AdminControlPlaneController absent = new AdminControlPlaneController(new AdminAuthorization(), null);
        assertEquals(Map.of("status", "UNKNOWN", "dlq", "operator-check-required"),
                absent.kafka(request, provider).body());
        assertEquals(Map.of("status", "STALE", "scope", "visible-institution"),
                controller.kpis(request, provider).body());
        assertEquals(Map.of("grafanaPath", "/grafana", "scope", "visible-institution"),
                controller.dashboards(request, provider).body());
        UUID institution = UUID.randomUUID();
        assertEquals(Map.of("scope", institution.toString()),
                controller.scope(request, provider, institution).body());
        assertEquals(HttpStatus.FORBIDDEN, controller.scope(request, null, institution).getStatus());
    }

    @Test
    void idpMetadataIsValidatedAndNeverExposesPlaceholders() {
        AdminControlPlaneController configured = new AdminControlPlaneController(new AdminAuthorization(),
                "UNKNOWN", " https://idp.example.test/realms/placement ");
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic idp review");
        assertEquals(Map.of("issuer", "https://idp.example.test/realms/placement", "status", "CONFIGURED"),
                configured.idp(request, provider).body());

        AdminControlPlaneController malformed = new AdminControlPlaneController(new AdminAuthorization(),
                "UNKNOWN", "${KEYCLOAK_ISSUER}");
        assertEquals(Map.of("issuer", "UNKNOWN", "status", "UNAVAILABLE"),
                malformed.idp(request, provider).body());

        for (String invalidIssuer : List.of(" ", "not a uri", "ftp://idp.example.test", "https:///missing-host",
                "https://synthetic-user@idp.example.test", "https://idp.example.test?param=synthetic",
                "https://idp.example.test#synthetic")) {
            AdminControlPlaneController invalid = new AdminControlPlaneController(new AdminAuthorization(),
                    "UNKNOWN", invalidIssuer);
            assertEquals(Map.of("issuer", "UNKNOWN", "status", "UNAVAILABLE"),
                    invalid.idp(request, provider).body());
        }
    }

    @Test
    void idpMetadataUsesTheJwtVerificationIssuer() {
        String issuer = "http://localhost:8180/realms/synthetic-admin";
        try (ApplicationContext context = ApplicationContext.builder().enableDefaultPropertySources(false)
                .properties(Map.of("micronaut.security.token.jwt.claims-validators.issuer", issuer,
                        "placementportal.security.mfa-assurance-source", "authenticator-backed")).start()) {
            AdminControlPlaneController controller = context.getBean(AdminControlPlaneController.class);
            Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                    Map.of("mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "authenticator-backed"));
            HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic idp review");
            assertEquals(Map.of("issuer", issuer, "status", "CONFIGURED"), controller.idp(request, provider).body());
        }
    }

    @Test
    void auditWindowAndReplayFailClosed() {
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic audit review");
        String from = Instant.parse("2026-01-01T00:00:00Z").toString();
        String to = Instant.parse("2026-01-02T00:00:00Z").toString();
        assertEquals(HttpStatus.OK, operations.audit(request, provider, from, to, 100).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, operations.audit(request, provider, from,
                Instant.parse("2026-03-01T00:00:00Z").toString(), 100).getStatus());
        HttpRequest<?> replayRequest = HttpRequest.POST("/", Map.of("dlqRecordId", UUID.randomUUID().toString(),
                        "scope", "GLOBAL_PROVIDER"))
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0001")
                .header("X-Correlation-Id", UUID.randomUUID().toString());
        assertEquals(HttpStatus.FORBIDDEN, operations.replay(HttpRequest.POST("/", Map.of("eventId", "event")),
                provider, Map.of("eventId", "event")).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.replay(replayRequest, provider, Map.of()).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.replay(replayRequest, provider, null).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.audit(HttpRequest.GET("/"), provider, from, to, 100).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, operations.audit(request, provider, "invalid", to, 100).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, operations.audit(request, provider, from, to, 101).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, operations.audit(request, provider, from, to, null).getStatus());
    }

    @Test
    void auditScopeIsExplicitAndInstitutionBound() {
        UUID institution = UUID.randomUUID();
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", "recent"));
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic audit review");
        String from = "2026-01-01T00:00:00Z";
        String to = "2026-01-02T00:00:00Z";
        assertEquals(HttpStatus.OK, operations.audit(request, operator, from, to, 10,
                "INSTITUTION", institution).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.audit(request, operator, from, to, 10,
                "INSTITUTION", UUID.randomUUID()).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.audit(request, operator, from, to, 10,
                "GLOBAL_PROVIDER", null).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.audit(request, operator, from, to, 10,
                "GLOBAL_PROVIDER", institution).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.audit(request, operator, from, to, 10,
                "INSTITUTION", null).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.audit(request, operator, from, to, 10,
                "INVALID", null).getStatus());
    }

    @Test
    void auditSearchForwardsBoundedFiltersAndFailsClosedWhenDependencyIsUnavailable() {
        UUID institution = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        UUID eventCorrelation = UUID.randomUUID();
        AuditSearchClient client = (bearer, reason, correlation, from, to, limit, scope, institutionId,
                                    action, actor, requestedTarget, outcome, requestedCorrelation, cursor) -> {
            assertEquals("INSTITUTION", scope);
            assertEquals(institution, institutionId);
            assertEquals("registration", action);
            assertEquals("student-1", actor);
            assertEquals(target, requestedTarget);
            assertEquals("SUCCESS", outcome);
            assertEquals(eventCorrelation, requestedCorrelation);
            assertEquals("cursor-1", cursor);
            return Map.of("scope", scope, "items", List.of(Map.of("action", action)), "nextCursor", "cursor-2");
        };
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", "recent"));
        AdminOperationsController bounded = new AdminOperationsController(
                new AdminAuthorization("authenticator-backed"), null, client);
        HttpRequest<?> request = HttpRequest.GET("/")
                .header("Authorization", "Bearer synthetic")
                .header("X-Access-Reason", "synthetic audit review")
                .header("X-Correlation-Id", UUID.randomUUID().toString());
        HttpResponse<Map<String, Object>> response = bounded.audit(request, operator,
                "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", 10,
                "INSTITUTION", institution, "registration", "student-1", target, "SUCCESS",
                eventCorrelation, "cursor-1");
        assertEquals(HttpStatus.OK, response.getStatus());
        assertEquals(1, ((List<?>) response.body().get("items")).size());
        AuditSearchClient unavailable = (bearer, reason, correlation, from, to, limit, scope, institutionId,
                                         action, actor, requestedTarget, outcome, requestedCorrelation, cursor) -> {
            throw new HttpAuditSearchClient.AuditSearchUnavailable("synthetic dependency outage");
        };
        AdminOperationsController degraded = new AdminOperationsController(
                new AdminAuthorization("authenticator-backed"), null, unavailable);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, degraded.audit(request, operator,
                "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", 10,
                "INSTITUTION", institution).getStatus());
    }

    @Test
    void replayValidatesContractIdentifiersAndCorrelation() {
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("iss", "https://synthetic.example.test", "mfa_assurance", "MFA_RECENT",
                        "mfa_assurance_source", "authenticator-backed"));
        HttpRequest<?> base = HttpRequest.POST("/", Map.of())
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0003");
        assertEquals(HttpStatus.BAD_REQUEST, operations.replay(base, provider,
                Map.of("dlqRecordId", "invalid", "scope", "GLOBAL_PROVIDER")).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, operations.replay(base, provider,
                Map.of("dlqRecordId", "1-1-1-1-1", "scope", "GLOBAL_PROVIDER")).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.replay(base, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "GLOBAL_PROVIDER",
                        "institutionId", "invalid")).getStatus());
        HttpRequest<?> invalidCorrelation = HttpRequest.POST("/", Map.of())
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0003")
                .header("X-Correlation-Id", "invalid");
        assertEquals(HttpStatus.BAD_REQUEST, operations.replay(invalidCorrelation, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "GLOBAL_PROVIDER"))
                .getStatus());
        HttpRequest<?> invalidTraceparent = HttpRequest.POST("/", Map.of())
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0004")
                .header("traceparent", "invalid");
        assertEquals(HttpStatus.BAD_REQUEST, operations.replay(invalidTraceparent, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "GLOBAL_PROVIDER"))
                .getStatus());
        assertEquals(HttpStatus.FORBIDDEN, operations.replay(base, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "INSTITUTION",
                        "institutionId", UUID.randomUUID().toString())).getStatus());
    }

}
