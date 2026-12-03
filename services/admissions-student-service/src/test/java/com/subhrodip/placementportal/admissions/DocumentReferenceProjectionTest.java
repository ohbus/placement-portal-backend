package com.subhrodip.placementportal.admissions;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class DocumentReferenceProjectionTest {
    private static final UUID DOCUMENT = UUID.randomUUID();
    private static final UUID INSTITUTION = UUID.randomUUID();
    private static final UUID EVENT = UUID.randomUUID();
    private static final String HASH = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    @Test
    void acceptsCleanAndQuarantinedEvents() {
        try (ApplicationContext context = ApplicationContext.builder()
                .enableDefaultPropertySources(false)
                .properties(Map.of("kafka.enabled", false))
                .build().registerSingleton(DataSource.class, dataSource()).start()) {
            assertNotNull(context.getBean(AdmissionService.class));
            DocumentReferenceProjection projection = context.getBean(DocumentReferenceProjection.class);
            assertDoesNotThrow(() -> projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600))));
            assertDoesNotThrow(() -> projection.consume(event("QUARANTINED", HASH, Instant.now().plusSeconds(600))));
        }
    }

    @Test
    void rejectsMalformedEnvelopeAndFields() {
        DocumentReferenceProjection projection = new DocumentReferenceProjection(dataSource(), new ObjectMapper());
        assertThrows(IllegalArgumentException.class, () -> projection.consume("{}"));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(event("AVAILABLE", HASH,
                Instant.now().plusSeconds(600)).replace("\"id\":\"" + EVENT + "\",", "")));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(event("AVAILABLE", "bad", Instant.now().plusSeconds(600))));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(event("AVAILABLE", HASH, Instant.now().minusSeconds(1))));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(event("UNKNOWN", HASH, Instant.now().plusSeconds(600))));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600))
                .replace("\"ownerHash\"", "\"missingHash\"")));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(
                event("AVAILABLE", HASH, Instant.now().plusSeconds(600))
                        .replace("\"specversion\":\"1.0\"", "\"specversion\":1")));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(
                event("AVAILABLE", HASH, Instant.now().plusSeconds(600))
                        .replace("\"schemaVersion\":\"v1\"", "\"schemaVersion\":\" \"")));
    }

    @Test
    void rejectsWrongSchemaAndType() {
        DocumentReferenceProjection projection = new DocumentReferenceProjection(dataSource(), new ObjectMapper());
        assertThrows(IllegalArgumentException.class, () -> projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600))
                .replace("\"schemaVersion\":\"v1\"", "\"schemaVersion\":\"v2\"")));
        assertThrows(IllegalArgumentException.class, () -> projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600))
                .replace("document.scan.completed", "other.event")));
    }

    @Test
    void ignoresAlreadyReceivedEvent() {
        DocumentReferenceProjection projection = new DocumentReferenceProjection(dataSourceReturning(0), new ObjectMapper());
        assertDoesNotThrow(() -> projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600))));
    }

    private static String event(String status, String hash, Instant expiresAt) {
        return "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\",\"id\":\"" + EVENT + "\","
                + "\"type\":\"document.scan.completed\",\"data\":{"
                + "\"documentId\":\"" + DOCUMENT + "\",\"institutionId\":\"" + INSTITUTION
                + "\",\"scanStatus\":\"" + status + "\",\"ownerHash\":\"" + hash
                + "\",\"expiresAt\":\"" + expiresAt + "\"}}";
    }

    private static DataSource dataSource() {
        return dataSourceReturning(1);
    }

    private static DataSource dataSourceReturning(int updateCount) {
        PreparedStatement statement = proxy(PreparedStatement.class, (proxy, method, args) ->
                method.getName().equals("executeUpdate") ? updateCount : defaultValue(method.getReturnType()));
        Connection connection = proxy(Connection.class, (proxy, method, args) ->
                method.getName().equals("prepareStatement") ? statement : defaultValue(method.getReturnType()));
        return proxy(DataSource.class, (proxy, method, args) ->
                method.getName().equals("getConnection") ? connection : defaultValue(method.getReturnType()));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        if (type == char.class) return '\0';
        return null;
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
