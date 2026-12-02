package com.subhrodip.placementportal.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class AuditEventConsumerTest {
    @Test
    void decodesVersionedAuditCloudEvent() {
        UUID event = UUID.randomUUID();
        UUID institution = UUID.randomUUID();
        UUID aggregate = UUID.randomUUID();
        UUID correlation = UUID.randomUUID();
        String payload = "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\",\"id\":\"" + event
                + "\",\"institutionId\":\"" + institution + "\",\"aggregateId\":\"" + aggregate
                + "\",\"correlationId\":\"" + correlation + "\",\"actorId\":\"actor\","
                + "\"time\":\"2026-01-01T00:00:00Z\",\"data\":{\"action\":\"REGISTER\","
                + "\"outcome\":\"SUCCESS\",\"retentionClass\":\"standard\",\"reason\":\"test\"}}";
        AuditIngestionService.AuditEvent decoded = AuditEventConsumer.decode(new ObjectMapper(), payload);
        assertEquals(event, decoded.eventId());
        assertEquals("REGISTER", decoded.action());
        assertEquals(institution, decoded.institutionId());
    }

    @Test
    void rejectsMalformedOrUnversionedAuditEvents() {
        assertThrows(IllegalArgumentException.class, () -> AuditEventConsumer.decode(new ObjectMapper(), "{}"));
        assertThrows(IllegalArgumentException.class, () -> AuditEventConsumer.decode(new ObjectMapper(),
                "{\"specversion\":\"1.0\",\"schemaVersion\":\"v2\"}"));
    }
}
