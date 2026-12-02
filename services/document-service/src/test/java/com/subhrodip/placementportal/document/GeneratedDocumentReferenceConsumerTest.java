package com.subhrodip.placementportal.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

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
        GeneratedDocumentReferenceConsumer consumer = new GeneratedDocumentReferenceConsumer(dataSource(), new ObjectMapper());
        assertDoesNotThrow(() -> consumer.consume(validPayload("private://transcripts/one")));
    }

    @Test
    void rejectsMalformedEnvelopeAndInvalidReference() {
        GeneratedDocumentReferenceConsumer consumer = new GeneratedDocumentReferenceConsumer(dataSource(), new ObjectMapper());
        assertThrows(IllegalArgumentException.class, () -> consumer.consume("{}"));
        assertThrows(IllegalArgumentException.class, () -> consumer.consume(validPayload("private://wrong/one")));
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

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
