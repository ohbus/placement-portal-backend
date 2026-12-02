package com.subhrodip.placementportal.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratedDocumentReferenceConsumerTest {
    @Test
    void rejectsNonPrivateTranscriptReferencesBeforeStorage() {
        GeneratedDocumentReferenceConsumer consumer = new GeneratedDocumentReferenceConsumer(null, new ObjectMapper());
        String payload = "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\","
                + "\"id\":\"00000000-0000-0000-0000-000000000001\","
                + "\"institutionId\":\"00000000-0000-0000-0000-000000000002\","
                + "\"aggregateId\":\"00000000-0000-0000-0000-000000000003\","
                + "\"correlationId\":\"00000000-0000-0000-0000-000000000004\","
                + "\"data\":{\"studentId\":\"00000000-0000-0000-0000-000000000005\","
                + "\"resultVersionId\":\"00000000-0000-0000-0000-000000000006\","
                + "\"documentReference\":\"https://public.invalid/transcript\"}}";
        assertThrows(IllegalArgumentException.class, () -> consumer.consume(payload));
    }

    @Test
    void projectsPrivateTranscriptReferenceWithoutCopyingBytes() {
        try (ApplicationContext context = ApplicationContext.builder()
                .enableDefaultPropertySources(false)
                .properties(Map.of("kafka.enabled", false))
                .build().registerSingleton(DataSource.class, dataSource()).start()) {
            GeneratedDocumentReferenceConsumer consumer = context.getBean(GeneratedDocumentReferenceConsumer.class);
            assertDoesNotThrow(() -> consumer.consume(validPayload("private://transcripts/one")));
        }
    }

    @Test
    void rejectsMalformedEnvelopeAndInvalidReference() {
        GeneratedDocumentReferenceConsumer consumer = new GeneratedDocumentReferenceConsumer(dataSource(), new ObjectMapper());
        assertThrows(IllegalArgumentException.class, () -> consumer.consume("{}"));
        assertThrows(IllegalArgumentException.class, () -> consumer.consume(validPayload("private://wrong/one")));
    }

    @Test
    void acceptsOptionalTraceparentAndRejectsBadUuid() {
        GeneratedDocumentReferenceConsumer consumer = new GeneratedDocumentReferenceConsumer(dataSource(), new ObjectMapper());
        assertDoesNotThrow(() -> consumer.consume(validPayload("private://transcripts/two")
                .replace("\"data\"", "\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\",\"data\"")));
        assertThrows(IllegalArgumentException.class,
                () -> consumer.consume(validPayload("private://transcripts/two").replace("000000000001", "not-a-uuid")));
    }

    @Test
    void mapsStorageFailureToBoundedDocumentError() {
        DataSource failing = proxy(DataSource.class, (proxy, method, args) -> {
            if (method.getName().equals("getConnection")) throw new SQLException("down");
            return null;
        });
        GeneratedDocumentReferenceConsumer consumer = new GeneratedDocumentReferenceConsumer(failing, new ObjectMapper());
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> consumer.consume(validPayload("private://transcripts/three")));
        assertTrue(failure.getCause() instanceof DocumentException);
    }

    @Test
    void rejectsMissingAndMismatchedRequiredFields() {
        GeneratedDocumentReferenceConsumer consumer = new GeneratedDocumentReferenceConsumer(dataSource(), new ObjectMapper());
        assertThrows(IllegalArgumentException.class,
                () -> consumer.consume(validPayload("private://transcripts/four").replace("\"v1\"", "\"v2\"")));
        assertThrows(IllegalArgumentException.class,
                () -> consumer.consume(validPayload("private://transcripts/four").replace("\"documentReference\":\"private://transcripts/four\"", "\"documentReference\":\"\"")));
        assertThrows(IllegalArgumentException.class,
                () -> consumer.consume(validPayload("private://transcripts/four").replace("\"data\":{", "\"other\":{")));
    }

    private static String validPayload(String reference) {
        return "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\","
                + "\"id\":\"00000000-0000-0000-0000-000000000001\","
                + "\"institutionId\":\"00000000-0000-0000-0000-000000000002\","
                + "\"aggregateId\":\"00000000-0000-0000-0000-000000000003\","
                + "\"correlationId\":\"00000000-0000-0000-0000-000000000004\","
                + "\"data\":{\"studentId\":\"00000000-0000-0000-0000-000000000005\","
                + "\"resultVersionId\":\"00000000-0000-0000-0000-000000000006\","
                + "\"documentReference\":\"" + reference + "\"}}";
    }

    private static DataSource dataSource() {
        PreparedStatement statement = proxy(PreparedStatement.class, (proxy, method, args) ->
                method.getName().equals("executeUpdate") ? 1 : null);
        Connection connection = proxy(Connection.class, (proxy, method, args) ->
                method.getName().equals("prepareStatement") ? statement : null);
        return proxy(DataSource.class, (proxy, method, args) ->
                method.getName().equals("getConnection") ? connection : null);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
