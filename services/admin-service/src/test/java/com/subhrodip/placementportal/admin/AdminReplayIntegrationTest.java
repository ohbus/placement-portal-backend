package com.subhrodip.placementportal.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminReplayIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ISSUER = "https://synthetic.example.test";
    private static final String MFA_SOURCE = "authenticator-backed";
    private static final String KEY = "synthetic-replay-key";
    private static final String TRACEPARENT = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";

    @Test
    void replayAcknowledgementsSurviveConcurrencyRestartAndDependencyFailure() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
             HttpClient client = HttpClient.newHttpClient()) {
            postgres.start();
            UUID record = UUID.randomUUID();
            Map<String, String> global = command(record, null);
            String provider;
            JsonNode original;
            try (EmbeddedServer first = start(postgres, true); EmbeddedServer replica = start(postgres, false)) {
                provider = token(first, "operator", null, "MFA_RECENT");
                var left = client.sendAsync(request(first, provider, global, UUID.randomUUID()),
                        HttpResponse.BodyHandlers.ofString());
                var right = client.sendAsync(request(replica, provider, global, UUID.randomUUID()),
                        HttpResponse.BodyHandlers.ofString());
                JsonNode firstResult = body(left.get(10, TimeUnit.SECONDS), 202);
                JsonNode secondResult = body(right.get(10, TimeUnit.SECONDS), 202);
                assertEquals(Set.of("ACCEPTED", "DUPLICATE"),
                        Set.of(firstResult.get("status").asText(), secondResult.get("status").asText()));
                assertSameAcknowledgement(firstResult, secondResult);
                original = firstResult;
            }

            try (EmbeddedServer restarted = start(postgres, false)) {
                JsonNode retry = body(client.send(request(restarted, provider, global, null),
                        HttpResponse.BodyHandlers.ofString()), 202);
                assertEquals("DUPLICATE", retry.get("status").asText());
                assertSameAcknowledgement(original, retry);

                JsonNode conflict = body(client.send(request(restarted, provider, command(UUID.randomUUID(), null), null),
                        HttpResponse.BodyHandlers.ofString()), 409);
                assertEquals("IDEMPOTENCY_CONFLICT", conflict.get("errorName").asText());
                assertFalse(conflict.has("commandId"));
                String otherProvider = token(restarted, "another-operator", null, "MFA_RECENT");
                assertEquals(409, client.send(request(restarted, otherProvider, global, null),
                        HttpResponse.BodyHandlers.ofString()).statusCode());

                String staleProvider = token(restarted, "operator", null, "MFA_STALE");
                assertEquals(403, client.send(request(restarted, staleProvider, global, null),
                        HttpResponse.BodyHandlers.ofString()).statusCode());
                UUID institution = UUID.randomUUID();
                UUID otherInstitution = UUID.randomUUID();
                String operator = token(restarted, "operator", institution, "MFA_RECENT");
                JsonNode scoped = body(client.send(request(restarted, operator, command(record, institution), null),
                        HttpResponse.BodyHandlers.ofString()), 202);
                assertEquals("ACCEPTED", scoped.get("status").asText());
                assertNotEquals(original.get("commandId"), scoped.get("commandId"));
                assertEquals(403, client.send(request(restarted, operator, command(record, otherInstitution), null),
                        HttpResponse.BodyHandlers.ofString()).statusCode());
                String otherOperator = token(restarted, "operator", otherInstitution, "MFA_RECENT");
                JsonNode otherScoped = body(client.send(request(restarted, otherOperator,
                        command(record, otherInstitution), null), HttpResponse.BodyHandlers.ofString()), 202);
                assertEquals("ACCEPTED", otherScoped.get("status").asText());
                assertNotEquals(scoped.get("commandId"), otherScoped.get("commandId"));

                try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                        postgres.getPassword()); var statement = connection.createStatement()) {
                    try (var rows = statement.executeQuery("select count(*) from replay_commands")) {
                        assertTrue(rows.next());
                        assertEquals(3, rows.getLong(1));
                    }
                    try (var rows = statement.executeQuery("select reason, traceparent from replay_commands "
                            + "where idempotency_key='" + KEY + "' and institution_id is null")) {
                        assertTrue(rows.next());
                        assertEquals("synthetic replay review", rows.getString("reason"));
                        assertEquals(TRACEPARENT, rows.getString("traceparent"));
                    }
                    statement.execute("create function suppress_replay() returns trigger language plpgsql"
                            + " as $$ begin return null; end; $$");
                    statement.execute("create trigger suppress_replay before insert on replay_commands"
                            + " for each row execute function suppress_replay()");
                    UUID unusedInstitution = UUID.randomUUID();
                    String unusedOperator = token(restarted, "operator", unusedInstitution, "MFA_RECENT");
                    assertEquals(503, client.send(request(restarted, unusedOperator, command(record, unusedInstitution),
                            null), HttpResponse.BodyHandlers.ofString()).statusCode());
                }

                postgres.stop();
                UUID correlation = UUID.randomUUID();
                HttpResponse<String> unavailable = client.send(request(restarted, provider, global, correlation),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals("application/problem+json", unavailable.headers().firstValue("Content-Type").orElseThrow());
                assertEquals(correlation.toString(), unavailable.headers().firstValue("X-Correlation-Id").orElseThrow());
                JsonNode problem = body(unavailable, 503);
                assertEquals("DEPENDENCY_UNAVAILABLE", problem.get("errorName").asText());
                assertFalse(problem.has("commandId"));
            }
        }
    }

    private static EmbeddedServer start(PostgreSQLContainer<?> postgres, boolean migrate) {
        return ApplicationContext.run(EmbeddedServer.class, Map.ofEntries(
                Map.entry("micronaut.server.port", -1),
                Map.entry("datasources.default.url", postgres.getJdbcUrl()),
                Map.entry("datasources.default.username", postgres.getUsername()),
                Map.entry("datasources.default.password", postgres.getPassword()),
                Map.entry("flyway.datasources.default.enabled", migrate),
                Map.entry("micronaut.security.token.jwt.claims-validators.issuer", ISSUER),
                Map.entry("micronaut.security.token.jwt.claims-validators.audience", "admin-service"),
                Map.entry("micronaut.security.token.jwt.signatures.secret.generator.secret",
                        "synthetic-admin-signing-key-with-at-least-thirty-two-bytes"),
                Map.entry("micronaut.security.token.jwt.signatures.jwks.keycloak.url", "http://127.0.0.1:65535/disabled"),
                Map.entry("placementportal.security.mfa-assurance-source", MFA_SOURCE),
                Map.entry("placementportal.telemetry.otlp-endpoint", "http://localhost:4317")));
    }

    private static String token(EmbeddedServer server, String subject, UUID institution, String assurance) {
        String role = institution == null ? "platform-super-admin" : "institution-operator";
        Map<String, Object> claims = new HashMap<>(Map.of("iss", ISSUER, "sub", subject, "aud", "admin-service",
                "exp", Instant.now().plusSeconds(120).getEpochSecond(), "roles", List.of(role),
                "mfa_assurance", assurance, "mfa_assurance_source", MFA_SOURCE));
        if (institution != null) {
            claims.put("institution_id", institution.toString());
        }
        return server.getApplicationContext().getBean(JwtTokenGenerator.class).generateToken(claims).orElseThrow();
    }

    private static Map<String, String> command(UUID record, UUID institution) {
        return institution == null ? Map.of("scope", "GLOBAL_PROVIDER", "dlqRecordId", record.toString())
                : Map.of("scope", "INSTITUTION", "dlqRecordId", record.toString(), "institutionId", institution.toString());
    }

    private static HttpRequest request(EmbeddedServer server, String token, Map<String, String> command,
                                       UUID correlation) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(server.getURI().resolve("/api/v1/admin/reliability/replay"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .header("X-Access-Reason", "synthetic replay review")
                .header("traceparent", TRACEPARENT)
                .header("Idempotency-Key", KEY);
        if (correlation != null) {
            request.header("X-Correlation-Id", correlation.toString());
        }
        return request.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(command))).build();
    }

    private static JsonNode body(HttpResponse<String> response, int status) throws Exception {
        assertEquals(status, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private static void assertSameAcknowledgement(JsonNode first, JsonNode retry) {
        assertEquals(first.get("commandId"), retry.get("commandId"));
        assertEquals(first.get("correlationId"), retry.get("correlationId"));
    }
}
