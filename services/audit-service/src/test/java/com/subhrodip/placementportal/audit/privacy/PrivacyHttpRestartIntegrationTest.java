package com.subhrodip.placementportal.audit.privacy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class PrivacyHttpRestartIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ISSUER = "https://issuer.example";
    private static final String AUDIENCE = "audit-service";
    private static final String SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test
    void authenticatedRequestsSurviveHttpServiceRestart() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED",
                System.getenv("TESTCONTAINERS_ENABLED"))),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed HTTP durability coverage");
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .load().migrate();
            UUID institution = UUID.randomUUID();
            seedPolicy(postgres, institution);
            UUID consentId = UUID.randomUUID();
            seedConsent(postgres, institution, consentId, "subject-http");
            UUID challenge = UUID.randomUUID();
            String subjectToken = token("subject-http", institution, challenge, false);
            UUID correlation = UUID.randomUUID();
            Map<String, UUID> requestIds = new HashMap<>();
            UUID requestId;

            try (EmbeddedServer server = start(postgres)) {
                HttpClient client = HttpClient.newHttpClient();
                HttpResponse<String> verification = send(client, server, "POST", "/api/v1/privacy/verifications",
                        subjectToken, "verification-key", correlation,
                        "{\"institutionId\":\"" + institution + "\",\"challengeId\":\"" + challenge + "\"}");
                assertEquals(201, verification.statusCode(), verification.body());
                UUID verificationId = UUID.fromString(JSON.readTree(verification.body()).get("verificationId").asText());
                String requestBody = "{\"institutionId\":\"" + institution + "\",\"verificationId\":\""
                        + verificationId + "\"}";
                HttpResponse<String> created = send(client, server, "POST", "/api/v1/privacy/requests/access",
                        subjectToken, "request-key", correlation, requestBody);
                assertEquals(201, created.statusCode(), created.body());
                requestId = UUID.fromString(JSON.readTree(created.body()).get("requestId").asText());
                requestIds.put("access", requestId);
                HttpResponse<String> duplicate = send(client, server, "POST", "/api/v1/privacy/requests/access",
                        subjectToken, "request-key", correlation, requestBody);
                assertEquals(201, duplicate.statusCode(), duplicate.body());
                assertEquals(requestId, UUID.fromString(JSON.readTree(duplicate.body()).get("requestId").asText()));

                String portabilityBody = "{\"institutionId\":\"" + institution + "\",\"verificationId\":\""
                        + verificationId + "\"}";
                HttpResponse<String> portability = send(client, server, "POST", "/api/v1/privacy/requests/portability",
                        subjectToken, "portability-key", correlation, portabilityBody);
                assertEquals(201, portability.statusCode(), portability.body());
                UUID portabilityId = UUID.fromString(JSON.readTree(portability.body()).get("requestId").asText());
                requestIds.put("portability", portabilityId);
                HttpResponse<String> portabilityDuplicate = send(client, server, "POST",
                        "/api/v1/privacy/requests/portability", subjectToken, "portability-key", correlation,
                        portabilityBody);
                assertEquals(201, portabilityDuplicate.statusCode(), portabilityDuplicate.body());
                assertEquals(portabilityId,
                        UUID.fromString(JSON.readTree(portabilityDuplicate.body()).get("requestId").asText()));

                String withdrawalBody = "{\"institutionId\":\"" + institution + "\",\"consentId\":\""
                        + consentId + "\",\"purpose\":\"placement\"}";
                HttpResponse<String> withdrawal = send(client, server, "POST", "/api/v1/privacy/consents/withdraw",
                        subjectToken, "withdraw-key", correlation, withdrawalBody);
                assertEquals(200, withdrawal.statusCode(), withdrawal.body());
                assertEquals("COMPLETED", JSON.readTree(withdrawal.body()).get("status").asText());
                HttpResponse<String> withdrawalDuplicate = send(client, server, "POST",
                        "/api/v1/privacy/consents/withdraw", subjectToken, "withdraw-key", correlation,
                        withdrawalBody);
                assertEquals(200, withdrawalDuplicate.statusCode(), withdrawalDuplicate.body());
                assertEquals("DUPLICATE", JSON.readTree(withdrawalDuplicate.body()).get("status").asText());

                String requestTemplate = "{\"institutionId\":\"" + institution
                        + "\",\"verificationId\":\"" + verificationId + "\"}";
                for (String operation : List.of("rectification", "restriction", "objection", "erasure-anonymization")) {
                    HttpResponse<String> operationResponse = send(client, server, "POST",
                            "/api/v1/privacy/requests/" + operation, subjectToken,
                            operation + "-key", correlation, requestTemplate);
                    assertEquals(201, operationResponse.statusCode(), operationResponse.body());
                    requestIds.put(operation, UUID.fromString(JSON.readTree(operationResponse.body())
                            .get("requestId").asText()));
                }
            }

            try (EmbeddedServer server = start(postgres)) {
                HttpClient client = HttpClient.newHttpClient();
                for (Map.Entry<String, UUID> request : requestIds.entrySet()) {
                    HttpResponse<String> status = send(client, server, "GET",
                            "/api/v1/privacy/requests/" + request.getValue(), subjectToken, null, correlation, null);
                    assertEquals(200, status.statusCode(), request.getKey() + ": " + status.body());
                    assertEquals(request.getValue().toString(), JSON.readTree(status.body()).get("requestId").asText());
                }
                requestId = requestIds.get("access");

                String adminToken = token("admin-http", institution, null, true);
                HttpResponse<String> missingReason = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + requestId + "/approve", adminToken,
                        "approve-missing-reason", correlation, "{\"institutionId\":\"" + institution + "\"}", null);
                assertEquals(400, missingReason.statusCode(), missingReason.body());

                UUID rejectedRequestId = requestIds.get("rectification");
                HttpResponse<String> missingMfa = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + rejectedRequestId + "/reject",
                        token("admin-no-mfa", institution, null, false), "reject-missing-mfa", correlation,
                        "{\"institutionId\":\"" + institution + "\"}", "review");
                assertEquals(403, missingMfa.statusCode(), missingMfa.body());
                HttpResponse<String> rejected = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + rejectedRequestId + "/reject", adminToken,
                        "reject-key", correlation, "{\"institutionId\":\"" + institution + "\"}", "review");
                assertEquals(200, rejected.statusCode(), rejected.body());
                assertEquals("REJECTED", JSON.readTree(rejected.body()).get("status").asText());
                HttpResponse<String> rejectionDuplicate = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + rejectedRequestId + "/reject", adminToken,
                        "reject-key", correlation, "{\"institutionId\":\"" + institution + "\"}", "review");
                assertEquals(200, rejectionDuplicate.statusCode(), rejectionDuplicate.body());
                assertEquals("REJECTED", JSON.readTree(rejectionDuplicate.body()).get("status").asText());

                HttpResponse<String> approved = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + requestId + "/approve", adminToken,
                        "approve-key", correlation, "{\"institutionId\":\"" + institution + "\"}", "review");
                assertEquals(200, approved.statusCode(), approved.body());
                assertEquals("APPROVED", JSON.readTree(approved.body()).get("status").asText());

                String exportBody = "{\"institutionId\":\"" + institution + "\",\"format\":\"JSON\"}";
                HttpResponse<String> exportUnavailable = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + requestId + "/export", adminToken,
                        "export-restart-key", correlation, exportBody, "review");
                assertEquals(503, exportUnavailable.statusCode(), exportUnavailable.body());
                HttpResponse<String> exportRetry = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + requestId + "/export", adminToken,
                        "export-restart-key", correlation, exportBody, "review");
                assertEquals(503, exportRetry.statusCode(), exportRetry.body());

                UUID otherInstitution = UUID.randomUUID();
                HttpResponse<String> crossInstitutionExport = send(client, server, "POST",
                        "/api/v1/admin/privacy/requests/" + requestId + "/export",
                        token("other-admin-http", otherInstitution, null, true), "other-export-key", correlation,
                        "{\"institutionId\":\"" + otherInstitution + "\",\"format\":\"JSON\"}", "review");
                assertEquals(404, crossInstitutionExport.statusCode(), crossInstitutionExport.body());

                HttpResponse<String> crossInstitution = send(client, server, "GET",
                        "/api/v1/privacy/requests/" + requestId, token("other-http", otherInstitution, null, false),
                        null, correlation, null);
                assertEquals(404, crossInstitution.statusCode(), crossInstitution.body());

                String governanceRecord = "{\"institutionId\":\"" + institution
                        + "\",\"record\":{\"value\":\"synthetic\"}}";
                for (String operation : List.of("notices", "retention-policies", "transfers",
                        "processing-activities", "dpias", "breaches", "data-inventory", "consent-records")) {
                    String path = "/api/v1/admin/privacy/" + operation;
                    HttpResponse<String> governanceMissingReason = send(client, server, "POST", path, adminToken,
                            operation + "-missing-reason", correlation,
                            "{\"institutionId\":\"" + institution + "\",\"record\":{\"value\":\"synthetic\"}}", null);
                    assertEquals(400, governanceMissingReason.statusCode(), governanceMissingReason.body());
                    HttpResponse<String> createdGovernance = send(client, server, "POST", path, adminToken,
                            operation + "-key", correlation, governanceRecord, "review");
                    assertEquals(201, createdGovernance.statusCode(), createdGovernance.body());
                    HttpResponse<String> duplicateGovernance = send(client, server, "POST", path, adminToken,
                            operation + "-key", correlation, governanceRecord, "review");
                    assertEquals(201, duplicateGovernance.statusCode(), duplicateGovernance.body());
                    assertEquals("DUPLICATE", JSON.readTree(duplicateGovernance.body()).get("status").asText());
                }

                String holdRecord = "{\"institutionId\":\"" + institution
                        + "\",\"record\":{\"institutionId\":\"" + institution
                        + "\",\"subjectRef\":\"subject-http\",\"reason\":\"legal hold\"}}";
                HttpResponse<String> hold = send(client, server, "POST", "/api/v1/admin/privacy/holds", adminToken,
                        "holds-key", correlation, holdRecord, "review");
                assertEquals(201, hold.statusCode(), hold.body());

                String policyRecord = "{\"institutionId\":\"" + institution
                        + "\",\"record\":{\"policyId\":\"governance-policy\",\"purpose\":\"privacy\","
                        + "\"noticeVersion\":\"v1\",\"retentionClass\":\"short\",\"legalBases\":[\"consent\"],"
                        + "\"consentRequired\":false,\"active\":true}}";
                HttpResponse<String> policy = send(client, server, "POST", "/api/v1/admin/privacy/policies", adminToken,
                        "policies-key", correlation, policyRecord, "review");
                assertEquals(201, policy.statusCode(), policy.body());
            }

            try (Connection connection = dataSource(postgres).getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "select count(*) from privacy_audit where correlation_id = ?")) {
                statement.setObject(1, correlation);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertNotEquals(0, result.getInt(1));
                }
            }
            try (Connection connection = dataSource(postgres).getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "select count(*) from privacy_artifacts where request_id = ?")) {
                statement.setObject(1, requestId);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(0, result.getInt(1), "failed export must not leave a durable artifact row");
                }
            }
            try (Connection connection = dataSource(postgres).getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "select count(*) from privacy_idempotency where operation = ? and idempotency_key = ?")) {
                statement.setString(1, "privacy.request.export");
                statement.setString(2, "export-restart-key");
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(0, result.getInt(1), "failed export must not claim its idempotency key");
                }
            }
        }
    }

    private static EmbeddedServer start(PostgreSQLContainer<?> postgres) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("micronaut.server.port", -1);
        properties.put("DB_URL", postgres.getJdbcUrl());
        properties.put("DB_USERNAME", postgres.getUsername());
        properties.put("DB_PASSWORD", postgres.getPassword());
        properties.put("datasources.default.url", postgres.getJdbcUrl());
        properties.put("datasources.default.username", postgres.getUsername());
        properties.put("datasources.default.password", postgres.getPassword());
        properties.put("micronaut.security.token.jwt.claims-validators.issuer", ISSUER);
        properties.put("micronaut.security.token.jwt.claims-validators.audience", AUDIENCE);
        properties.put("micronaut.security.token.jwt.signatures.secret.test.secret", SECRET);
        properties.put("micronaut.security.token.jwt.signatures.secret.test.jws-algorithm", "HS256");
        properties.put("micronaut.security.token.jwt.signatures.jwks.keycloak.url", "http://127.0.0.1:65535/disabled");
        properties.put("placementportal.security.mfa-assurance-source", "keycloak");
        properties.put("placementportal.privacy.artifact-endpoint", "http://127.0.0.1:65535");
        return ApplicationContext.run(EmbeddedServer.class, properties);
    }

    private static HttpResponse<String> send(HttpClient client, EmbeddedServer server, String method, String path,
                                             String token, String idempotencyKey, UUID correlationId, String body)
            throws Exception {
        return send(client, server, method, path, token, idempotencyKey, correlationId, body, "review");
    }

    private static HttpResponse<String> send(HttpClient client, EmbeddedServer server, String method, String path,
                                             String token, String idempotencyKey, UUID correlationId, String body,
                                             String reason) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(server.getURI().resolve(path))
                .header("Authorization", "Bearer " + token)
                .header("X-Correlation-Id", correlationId.toString());
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        if (reason != null && path.startsWith("/api/v1/admin/")) request.header("X-Access-Reason", reason);
        if (body != null) request.header("Content-Type", "application/json");
        if ("GET".equals(method)) request.GET();
        else request.method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String token(String subject, UUID institution, UUID challenge, boolean admin) throws Exception {
        Map<String, Object> header = Map.of("alg", "HS256", "typ", "JWT");
        Map<String, Object> claims = new HashMap<>();
        claims.put("iss", ISSUER);
        claims.put("aud", AUDIENCE);
        claims.put("sub", subject);
        claims.put("iat", Instant.now().getEpochSecond());
        claims.put("nbf", Instant.now().minusSeconds(1).getEpochSecond());
        claims.put("exp", Instant.now().plusSeconds(600).getEpochSecond());
        if (institution != null) claims.put("institution_id", institution.toString());
        if (challenge != null) {
            claims.put("privacy_subject_verified", "true");
            claims.put("privacy_challenge_id", challenge.toString());
            claims.put("privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString());
        }
        claims.put("mfa_assurance_source", "keycloak");
        if (admin) {
            claims.put("mfa_assurance", "MFA_RECENT");
            claims.put("roles", List.of("platform-super-admin"));
        }
        String encodedHeader = encode(JSON.writeValueAsBytes(header));
        String encodedClaims = encode(JSON.writeValueAsBytes(claims));
        String signingInput = encodedHeader + "." + encodedClaims;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return signingInput + "." + encode(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static PGSimpleDataSource dataSource(PostgreSQLContainer<?> postgres) {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(postgres.getJdbcUrl());
        source.setUser(postgres.getUsername());
        source.setPassword(postgres.getPassword());
        return source;
    }

    private static void seedPolicy(PostgreSQLContainer<?> postgres, UUID institution) throws Exception {
        try (Connection connection = dataSource(postgres).getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     insert into privacy_policies(policy_id, institution_id, purpose, legal_basis, notice_version,
                       retention_class, consent_required, active, recorded_at)
                     values ('default', ?, 'privacy', 'legal-obligation', 'v1', 'short', false, true, now())
                     """)) {
            statement.setObject(1, institution);
            statement.executeUpdate();
        }
    }

    private static void seedConsent(PostgreSQLContainer<?> postgres, UUID institution, UUID consentId,
                                    String subject) throws Exception {
        try (Connection connection = dataSource(postgres).getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     insert into privacy_consents(consent_id, institution_id, subject_ref, purpose, status, effective_at)
                     values (?, ?, ?, 'placement', 'GRANTED', now())
                     """)) {
            statement.setObject(1, consentId);
            statement.setObject(2, institution);
            statement.setString(3, subject);
            statement.executeUpdate();
        }
    }
}
