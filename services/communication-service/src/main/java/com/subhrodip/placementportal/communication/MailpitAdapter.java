package com.subhrodip.placementportal.communication;

import io.micronaut.context.annotation.Value;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Singleton
@Named("mailpit")
public final class MailpitAdapter implements DeliveryAdapter {
    private final URI endpoint;
    private final String sender;
    private final HttpClient client;

    public MailpitAdapter(@Value("${placementportal.mailpit.endpoint:http://localhost:8025/api/v1/send}") String endpoint,
                          @Value("${placementportal.mailpit.sender:no-reply@placementportal.local}") String sender) {
        this(URI.create(endpoint), sender, HttpClient.newHttpClient());
    }

    MailpitAdapter(URI endpoint, String sender, HttpClient client) {
        this.endpoint = endpoint;
        this.sender = sender;
        this.client = client;
    }

    @Override
    public String send(UUID noticeId, RecipientCommand recipient, String subject, String body) {
        String payload = "{\"From\":{\"Email\":\"" + escape(sender) + "\"},"
                + "\"To\":[{\"Email\":\"" + escape(recipient.destination()) + "\"}],"
                + "\"Subject\":\"" + escape(subject) + "\",\"Text\":\"" + escape(body) + "\"}";
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new NoticeException(NoticeException.Code.ADAPTER_UNAVAILABLE);
            }
            return "mailpit:" + noticeId;
        } catch (NoticeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new NoticeException(NoticeException.Code.ADAPTER_UNAVAILABLE, exception);
        }
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }
}
