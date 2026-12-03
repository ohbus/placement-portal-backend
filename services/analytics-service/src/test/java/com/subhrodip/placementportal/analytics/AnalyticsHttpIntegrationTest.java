package com.subhrodip.placementportal.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalyticsHttpIntegrationTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final String ISSUER = "https://synthetic.example.test";
    private static final String SOURCE = "synthetic-test-only";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void explicitIngressPreservesScopedLifecycleProjectionsAcrossRestart() throws Exception {
        Map<String, String> lifecycle = Map.of(
                "student.application.submitted", "application-conversion",
                "student.enrolled", "enrolment-total",
                "academics.registration.completed", "registration-completion",
                "attendance.marked", "attendance-shortage",
                "finance.payment.updated", "fees-demanded-collected-outstanding",
                "assessment.marks.completed", "marks-completion",
                "assessment.result.published", "results-published");
        UUID enrolledId = UUID.randomUUID();
        String enrolled = event(enrolledId, "student.enrolled", Instant.now(), Map.of());
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
             HttpClient client = HttpClient.newHttpClient()) {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            postgres.start();
            Metrics.addRegistry(registry);
            try {
                try (EmbeddedServer server = start(postgres, true)) {
                    String token = token(server, INSTITUTION, SOURCE);
                    assertEquals(401, send(client, server, "POST", "/events", enrolled, null).statusCode());
                    for (var entry : lifecycle.entrySet()) {
                        Map<String, Object> data = switch (entry.getKey()) {
                            case "attendance.marked" -> Map.of("shortage", true);
                            case "finance.payment.updated" -> Map.of("status", "SUCCEEDED", "amount", "12.50");
                            default -> Map.of();
                        };
                        String payload = entry.getKey().equals("student.enrolled") ? enrolled
                                : event(UUID.randomUUID(), entry.getKey(), Instant.now(), data);
                        assertEquals("APPLIED", body(send(client, server, "POST", "/events", payload, token)).path("outcome").asText());
                        JsonNode snapshot = body(send(client, server, "GET", "/kpis/" + entry.getValue() + "/" + INSTITUTION, null, token));
                        assertEquals("FRESH", snapshot.path("freshness").asText());
                        assertEquals(entry.getKey().equals("finance.payment.updated") ? 12.5 : 1, snapshot.path("value").asDouble());
                    }
                    assertTrue(send(client, server, "POST", "/events", enrolled, token(server, OTHER, SOURCE)).statusCode() >= 400);
                    assertTrue(send(client, server, "POST", "/events", enrolled, token(server, INSTITUTION, "untrusted")).statusCode() >= 400);
                    assertTrue(send(client, server, "GET", "/kpis/enrolment-total/" + INSTITUTION, null, token(server, OTHER, SOURCE)).statusCode() >= 400);
                    String old = event(UUID.randomUUID(), "communication.notice.delivered", Instant.now().minusSeconds(600), Map.of());
                    assertEquals("APPLIED", body(send(client, server, "POST", "/events", old, token)).path("outcome").asText());
                    assertEquals("STALE", body(send(client, server, "GET", "/kpis/notices-delivered/" + INSTITUTION, null, token)).path("freshness").asText());
                    var counter = registry.find("analytics.kpi.queries").tags("kpi", "notices-delivered", "freshness", "STALE").counter();
                    assertTrue(counter != null && counter.count() >= 1);
                    assertEquals(Set.of("kpi", "freshness"), counter.getId().getTags().stream().map(tag -> tag.getKey()).collect(Collectors.toSet()));
                }
                try (EmbeddedServer restarted = start(postgres, false)) {
                    String token = token(restarted, INSTITUTION, SOURCE);
                    assertEquals("DUPLICATE", body(send(client, restarted, "POST", "/events", enrolled, token)).path("outcome").asText());
                    assertEquals(1, body(send(client, restarted, "GET", "/kpis/enrolment-total/" + INSTITUTION, null, token)).path("value").asInt());
                }
            } finally {
                Metrics.removeRegistry(registry);
                registry.close();
            }
        }
    }

    private static EmbeddedServer start(PostgreSQLContainer<?> postgres, boolean migrate) {
        return ApplicationContext.run(EmbeddedServer.class, Map.ofEntries(
                Map.entry("micronaut.server.port", -1), Map.entry("datasources.default.url", postgres.getJdbcUrl()),
                Map.entry("datasources.default.username", postgres.getUsername()), Map.entry("datasources.default.password", postgres.getPassword()),
                Map.entry("flyway.datasources.default.enabled", migrate),
                Map.entry("micronaut.security.token.jwt.claims-validators.issuer", ISSUER),
                Map.entry("micronaut.security.token.jwt.claims-validators.audience", "analytics-service"),
                Map.entry("micronaut.security.token.jwt.signatures.secret.generator.secret", "synthetic-analytics-signing-key-with-at-least-thirty-two-bytes"),
                Map.entry("micronaut.security.token.jwt.signatures.jwks.keycloak.url", "http://127.0.0.1:65535/disabled"),
                Map.entry("placementportal.security.mfa-assurance-source", SOURCE),
                Map.entry("placementportal.telemetry.otlp-endpoint", "http://127.0.0.1:4317")));
    }

    private static String token(EmbeddedServer server, UUID institution, String source) {
        return server.getApplicationContext().getBean(JwtTokenGenerator.class).generateToken(Map.of(
                "iss", ISSUER, "sub", "synthetic-operator", "aud", "analytics-service", "exp", Instant.now().plusSeconds(120).getEpochSecond(),
                "roles", List.of("institution-operator"), "institution_id", institution.toString(),
                "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", source)).orElseThrow();
    }

    private static String event(UUID id, String type, Instant time, Map<String, Object> data) throws Exception {
        return JSON.writeValueAsString(Map.of("eventId", id, "type", type, "institutionId", INSTITUTION,
                "occurredAt", time.toString(), "correlationId", UUID.randomUUID(), "data", data));
    }

    private static HttpResponse<String> send(HttpClient client, EmbeddedServer server, String method, String path, String payload, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(server.getURI().resolve("/api/v1/analytics" + path)).timeout(Duration.ofSeconds(15));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (payload != null) request.header("Content-Type", "application/json");
        request.header("X-Access-Reason", "synthetic explicit ingress");
        return client.send(request.method(method, payload == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode body(HttpResponse<String> response) throws Exception {
        assertTrue(response.statusCode() >= 200 && response.statusCode() < 300, response.body());
        return JSON.readTree(response.body());
    }
}
