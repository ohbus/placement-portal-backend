package com.subhrodip.placementportal.communication;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class MailpitAdapterTest {
    @Test
    void postsMessageToMailpitWithoutExposingResponseData() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/send", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes()));
            exchange.sendResponseHeaders(202, 0);
            exchange.getResponseBody().close();
        });
        server.start();
        try {
            MailpitAdapter adapter = new MailpitAdapter(URI.create("http://localhost:" + server.getAddress().getPort() + "/send"),
                    "no-reply@example.edu", HttpClient.newHttpClient());
            String reference = adapter.send(UUID.randomUUID(),
                    new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                    "Welcome", "Synthetic body");
            assertTrue(reference.startsWith("mailpit:"));
            assertTrue(requestBody.get().contains("student@example.edu"));
            assertTrue(requestBody.get().contains("Synthetic body"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void nonSuccessResponseAndUnavailableEndpointFailClosed() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/fail", exchange -> {
            exchange.sendResponseHeaders(503, 0);
            exchange.getResponseBody().close();
        });
        server.start();
        try {
            MailpitAdapter adapter = new MailpitAdapter(URI.create("http://localhost:" + server.getAddress().getPort() + "/fail"),
                    "no-reply@example.edu", HttpClient.newHttpClient());
            assertEquals(NoticeException.Code.ADAPTER_UNAVAILABLE, assertThrows(NoticeException.class,
                    () -> adapter.send(UUID.randomUUID(), new RecipientCommand("student", NoticeChannel.EMAIL,
                            "student@example.edu"), "Welcome", "Synthetic body")).code());
        } finally {
            server.stop(0);
        }
        MailpitAdapter unavailable = new MailpitAdapter(URI.create("http://localhost:1/unavailable"),
                "no-reply@example.edu", HttpClient.newHttpClient());
        assertEquals(NoticeException.Code.ADAPTER_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> unavailable.send(UUID.randomUUID(), new RecipientCommand("student", NoticeChannel.EMAIL,
                        "student@example.edu"), "Welcome", "Synthetic body")).code());
        assertThrows(NoticeException.class, () -> new MailpitAdapter("http://localhost:1/unavailable",
                "no-reply@example.edu").send(UUID.randomUUID(), new RecipientCommand("student", NoticeChannel.EMAIL,
                "student@example.edu"), "Welcome", "Synthetic body"));
    }
}
