package com.subhrodip.placementportal.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.Builder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.List;

@Singleton
final class HttpAuditSearchClient implements AuditSearchClient {
    private final URI endpoint;
    private final ObjectMapper objectMapper;
    private final HttpClient client;

    @Inject
    HttpAuditSearchClient(@Value("${placementportal.audit-service-url:http://localhost:8088}") String endpoint) {
        this(URI.create(endpoint), new ObjectMapper(), HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
    }

    HttpAuditSearchClient(URI endpoint, ObjectMapper objectMapper, HttpClient client) {
        this.endpoint = endpoint;
        this.objectMapper = objectMapper;
        this.client = client;
    }

    Map<String, Object> search(String bearer, String reason, String correlation, String from, String to, int limit,
                               String scope, UUID institutionId) {
        return search(bearer, reason, correlation, from, to, limit, scope, institutionId,
                null, null, null, null, null, null);
    }

    @Override
    public Map<String, Object> search(String bearer, String reason, String correlation, String from, String to, int limit,
                                      String scope, UUID institutionId, String action, String actor, UUID target,
                                      String outcome, UUID eventCorrelation, String cursor) {
        StringBuilder query = new StringBuilder("scope=").append(encode(scope))
                .append("&from=").append(encode(from)).append("&to=").append(encode(to))
                .append("&limit=").append(limit);
        if (institutionId != null) query.append("&institutionId=").append(encode(institutionId.toString()));
        append(query, "action", action);
        append(query, "actor", actor);
        append(query, "target", target == null ? null : target.toString());
        append(query, "outcome", outcome);
        append(query, "correlation", eventCorrelation == null ? null : eventCorrelation.toString());
        append(query, "cursor", cursor);
        URI targetUri = URI.create(endpoint.toString().replaceAll("/$", "") + "/api/v1/audit/admin/events?" + query);
        if (bearer == null || !bearer.startsWith("Bearer ") || reason == null || reason.isBlank()) {
            throw new AuditSearchUnavailable("audit search credentials are missing");
        }
        Builder builder = HttpRequest.newBuilder(targetUri)
                .timeout(Duration.ofSeconds(5)).header("Authorization", bearer)
                .header("X-Access-Reason", reason).GET();
        if (correlation != null) builder.header("X-Correlation-Id", correlation);
        try {
            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new AuditSearchUnavailable("audit search dependency returned " + response.statusCode());
            Map<String, Object> parsed = objectMapper.readValue(response.body(), new TypeReference<>() { });
            if (!(parsed.get("items") instanceof List<?>)) throw new AuditSearchUnavailable("audit search response is invalid");
            return Map.copyOf(parsed);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AuditSearchUnavailable("audit search dependency is unavailable", failure);
        } catch (IOException | RuntimeException failure) {
            if (failure instanceof AuditSearchUnavailable unavailable) throw unavailable;
            throw new AuditSearchUnavailable("audit search dependency is unavailable", failure);
        }
    }

    private static void append(StringBuilder query, String name, String value) {
        if (value != null && !value.isBlank()) query.append('&').append(name).append('=').append(encode(value));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    static final class AuditSearchUnavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;
        AuditSearchUnavailable(String message) { super(message); }
        AuditSearchUnavailable(String message, Throwable cause) { super(message, cause); }
    }
}
