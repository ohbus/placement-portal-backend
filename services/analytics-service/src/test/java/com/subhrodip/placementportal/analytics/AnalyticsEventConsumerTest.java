package com.subhrodip.placementportal.analytics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AnalyticsEventConsumerTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID EVENT_ID = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000301");

    @Test
    void consumesDomainTopicsIntoTheProjectionService() {
        RecordingStore store = new RecordingStore();
        AnalyticsEventConsumer consumer = new AnalyticsEventConsumer(new ObjectMapper(),
                new AnalyticsProjectionService(store, Clock.systemUTC()));
        String payload = """
                {"specversion":"1.0","id":"%s","type":"student.enrolled","time":"2026-01-01T00:00:00Z",
                 "schemaVersion":"v1","institutionId":"%s","correlationId":"%s","data":{}}
                """.formatted(EVENT_ID, INSTITUTION, CORRELATION_ID);

        consumer.applicationSubmitted(payload);
        consumer.enrolled(payload);
        consumer.registration(payload);
        consumer.attendance(payload);
        consumer.payment(payload);
        consumer.resultPublished(payload);
        consumer.noticeDelivered(payload);

        assertEquals(1, store.applied);
        assertEquals("student.enrolled", store.last.type());
    }

    @Test
    void rejectsMalformedOrIncompleteCloudEvents() {
        ObjectMapper mapper = JsonMapper.builder().build();
        assertThrows(IllegalArgumentException.class,
                () -> AnalyticsEventConsumer.decode(mapper, "{}"));
        assertThrows(IllegalArgumentException.class,
                () -> AnalyticsEventConsumer.decode(mapper, "not-json"));
    }

    private static final class RecordingStore implements AnalyticsStore {
        private final Map<String, KpiSnapshot> values = new HashMap<>();
        private int applied;
        private ProjectionEvent last;

        @Override
        public boolean claim(ProjectionEvent event) {
            if (last != null && last.eventId().equals(event.eventId())) {
                return false;
            }
            last = event;
            return true;
        }

        @Override
        public void apply(UUID institutionId, String kpiId, BigDecimal delta, ProjectionEvent event) {
            applied++;
            values.put(kpiId, new KpiSnapshot(kpiId, institutionId, delta, event.occurredAt(), "FRESH",
                    event.eventId()));
        }

        @Override
        public KpiSnapshot read(UUID institutionId, String kpiId, Instant now) {
            return values.getOrDefault(kpiId, new KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO,
                    null, "NEVER", null));
        }

        @Override
        public void quarantine(ProjectionEvent event, String reason) {
        }

        @Override
        public void clear(UUID institutionId) {
        }
    }
}
