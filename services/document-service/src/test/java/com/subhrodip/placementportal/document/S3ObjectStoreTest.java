package com.subhrodip.placementportal.document;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class S3ObjectStoreTest {
    @Test
    void storesDeletesAndPresignsPrivateObjects() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(exchange.getRequestMethod().equals("DELETE") ? 204 : 200, -1);
            exchange.close();
        });
        server.start();
        try {
            S3ObjectStore store = new S3ObjectStore("http://127.0.0.1:" + server.getAddress().getPort(),
                    "us-east-1", "minioadmin", "example-only-change-me", "private-documents");
            store.put("institution/document", "bytes".getBytes(), "application/pdf");
            store.delete("institution/document");
            DownloadCapability capability = store.issueDownload(UUID.randomUUID(), "institution/document",
                    Duration.ofSeconds(30));
            store.close();

            assertEquals(2, requests.get());
            assertTrue(capability.url().contains("institution%2Fdocument")
                    || capability.url().contains("institution/document"));
            assertTrue(capability.expiresAt().isAfter(Instant.now()));
        } finally {
            server.stop(0);
        }
    }
}
