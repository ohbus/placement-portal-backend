package com.subhrodip.placementportal.admin;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdminControlPlaneTest {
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
    }
    @Test
    void authorizedProviderReceivesControlPlaneResponses() {
        AdminControlPlaneController controller = new AdminControlPlaneController(new AdminAuthorization());
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic review");
        assertEquals(Map.of("issuer", "UNKNOWN", "status", "UNAVAILABLE"),
                controller.idp(request, provider).body());
        assertEquals(Map.of("status", "UP", "source", "local-control-plane"),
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

        for (String invalidIssuer : List.of(" ", "not a uri", "ftp://idp.example.test", "https:///missing-host")) {
            AdminControlPlaneController invalid = new AdminControlPlaneController(new AdminAuthorization(),
                    "UNKNOWN", invalidIssuer);
            assertEquals(Map.of("issuer", "UNKNOWN", "status", "UNAVAILABLE"),
                    invalid.idp(request, provider).body());
        }
    }

    @Test
    void auditWindowAndReplayFailClosed() {
        AdminOperationsController controller = new AdminOperationsController(new AdminAuthorization());
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic audit review");
        String from = Instant.parse("2026-01-01T00:00:00Z").toString();
        String to = Instant.parse("2026-01-02T00:00:00Z").toString();
        assertEquals(HttpStatus.OK, controller.audit(request, provider, from, to, 100).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.audit(request, provider, from,
                Instant.parse("2026-03-01T00:00:00Z").toString(), 100).getStatus());
        HttpRequest<?> replayRequest = HttpRequest.POST("/", Map.of("dlqRecordId", UUID.randomUUID().toString(),
                        "scope", "GLOBAL_PROVIDER"))
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0001")
                .header("X-Correlation-Id", UUID.randomUUID().toString());
        assertEquals(HttpStatus.ACCEPTED, controller.replay(replayRequest, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "GLOBAL_PROVIDER")).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.replay(HttpRequest.POST("/", Map.of("eventId", "event")),
                provider, Map.of("eventId", "event")).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.replay(replayRequest, provider, Map.of()).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.audit(HttpRequest.GET("/"), provider, from, to, 100).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.audit(request, provider, "invalid", to, 100).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.audit(request, provider, from, to, 101).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.audit(request, provider, from, to, null).getStatus());
    }

    @Test
    void institutionReplayRequiresMatchingScope() {
        UUID institution = UUID.randomUUID();
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", "recent"));
        AdminOperationsController controller = new AdminOperationsController(new AdminAuthorization());
        HttpRequest<?> request = HttpRequest.POST("/", Map.of())
                .header("X-Access-Reason", "synthetic institution replay")
                .header("Idempotency-Key", "replay-0002");
        assertEquals(HttpStatus.ACCEPTED, controller.replay(request, operator, Map.of(
                "dlqRecordId", UUID.randomUUID().toString(), "scope", "INSTITUTION",
                "institutionId", institution.toString())).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.replay(request, operator, Map.of(
                "dlqRecordId", UUID.randomUUID().toString(), "scope", "INSTITUTION",
                "institutionId", UUID.randomUUID().toString())).getStatus());
    }

    @Test
    void auditScopeIsExplicitAndInstitutionBound() {
        UUID institution = UUID.randomUUID();
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", "recent"));
        AdminOperationsController controller = new AdminOperationsController(new AdminAuthorization());
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic audit review");
        String from = "2026-01-01T00:00:00Z";
        String to = "2026-01-02T00:00:00Z";
        assertEquals(HttpStatus.OK, controller.audit(request, operator, from, to, 10,
                "INSTITUTION", institution).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.audit(request, operator, from, to, 10,
                "INSTITUTION", UUID.randomUUID()).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.audit(request, operator, from, to, 10,
                "GLOBAL_PROVIDER", null).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.audit(request, operator, from, to, 10,
                "GLOBAL_PROVIDER", institution).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.audit(request, operator, from, to, 10,
                "INSTITUTION", null).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.audit(request, operator, from, to, 10,
                "INVALID", null).getStatus());
    }

    @Test
    void replayValidatesContractIdentifiersAndCorrelation() {
        AdminOperationsController controller = new AdminOperationsController(new AdminAuthorization());
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        HttpRequest<?> base = HttpRequest.POST("/", Map.of())
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0003");
        assertEquals(HttpStatus.BAD_REQUEST, controller.replay(base, provider,
                Map.of("dlqRecordId", "invalid", "scope", "GLOBAL_PROVIDER")).getStatus());
        HttpRequest<?> invalidCorrelation = HttpRequest.POST("/", Map.of())
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0003")
                .header("X-Correlation-Id", "invalid");
        assertEquals(HttpStatus.BAD_REQUEST, controller.replay(invalidCorrelation, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "GLOBAL_PROVIDER"))
                .getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.replay(base, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "INSTITUTION",
                        "institutionId", UUID.randomUUID().toString())).getStatus());
    }

    @Test
    void replayRetriesAreIdempotentAndConflictsAreRejected() {
        AdminOperationsController controller = new AdminOperationsController(new AdminAuthorization());
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        UUID record = UUID.randomUUID();
        HttpRequest<?> request = HttpRequest.POST("/", Map.of())
                .header("X-Access-Reason", "synthetic replay review")
                .header("Idempotency-Key", "replay-0004")
                .header("X-Correlation-Id", UUID.randomUUID().toString());
        Map<String, String> command = Map.of("dlqRecordId", record.toString(), "scope", "GLOBAL_PROVIDER");
        Map<String, String> first = controller.replay(request, provider, command).body();
        Map<String, String> duplicate = controller.replay(request, provider, command).body();
        assertEquals("ACCEPTED", first.get("status"));
        assertEquals("DUPLICATE", duplicate.get("status"));
        assertEquals(first.get("commandId"), duplicate.get("commandId"));
        assertEquals(HttpStatus.CONFLICT, controller.replay(request, provider,
                Map.of("dlqRecordId", UUID.randomUUID().toString(), "scope", "GLOBAL_PROVIDER")).getStatus());
    }

}
