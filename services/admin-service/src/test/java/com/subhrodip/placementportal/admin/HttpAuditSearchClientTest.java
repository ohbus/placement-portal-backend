package com.subhrodip.placementportal.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HttpAuditSearchClientTest {
    @Test
    void forwardsScopeCredentialsAndParsesBoundedResults() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        try {
            server.createContext("/api/v1/audit/admin/events", exchange -> {
                assertEquals("Bearer token", exchange.getRequestHeaders().getFirst("Authorization"));
                assertEquals("review", exchange.getRequestHeaders().getFirst("X-Access-Reason"));
                if (exchange.getRequestURI().getQuery().contains("limit=9")) {
                    exchange.sendResponseHeaders(503, 0);
                    exchange.close();
                    return;
                }
                if (exchange.getRequestURI().getQuery().contains("limit=8")) {
                    byte[] invalid = "not-json".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, invalid.length);
                    exchange.getResponseBody().write(invalid);
                    exchange.close();
                    return;
                }
                byte[] body = "{\"scope\":\"INSTITUTION\",\"items\":[{\"action\":\"registration\"}],\"nextCursor\":\"\"}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            HttpAuditSearchClient client = new HttpAuditSearchClient(
                    URI.create("http://localhost:" + server.getAddress().getPort()), new ObjectMapper(), HttpClient.newHttpClient());
            Map<String, Object> response = client.search("Bearer token", "review", null,
                    "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", 10,
                    "INSTITUTION", UUID.randomUUID());
            assertEquals("INSTITUTION", response.get("scope"));
            assertThrows(HttpAuditSearchClient.AuditSearchUnavailable.class,
                    () -> client.search("Bearer token", "review", null, null, null, 9, "GLOBAL_PROVIDER", null));
            assertThrows(HttpAuditSearchClient.AuditSearchUnavailable.class,
                    () -> client.search("Bearer token", "review", null, null, null, 8, "GLOBAL_PROVIDER", null));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void failsClosedForMissingCredentialsAndBadDependency() throws Exception {
        HttpAuditSearchClient client = new HttpAuditSearchClient(URI.create("http://127.0.0.1:1"),
                new ObjectMapper(), HttpClient.newHttpClient());
        assertThrows(HttpAuditSearchClient.AuditSearchUnavailable.class,
                () -> client.search(null, null, null, "from", "to", 10, "GLOBAL_PROVIDER", null));
    }
}
