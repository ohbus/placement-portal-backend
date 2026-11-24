package com.subhrodip.placementportal.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.security.authentication.Authentication;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TopologyEventContractTest {
    private static final String SCHEMA =
            "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json";
    private static final UUID INSTITUTION_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000010");

    @Test
    void institutionEventRetainsTypedAwardingField() throws Exception {
        InstitutionService service = new InstitutionService(null, new ObjectMapper(), null);
        String payload = service.eventPayload(
                "00000000-0000-0000-0000-000000000011",
                new Institution(INSTITUTION_ID, "Synthetic University", "UNIVERSITY", null, true),
                authentication(), CORRELATION_ID, CORRELATION_ID, null);

        JsonNode event = new ObjectMapper().readTree(payload);
        assertEquals(SCHEMA, event.get("dataschema").asText());
        assertEquals(Set.of("institutionId", "name", "type", "awardingInstitutionId", "active"), fieldNames(event.get("data")));
        assertTrue(event.get("data").get("awardingInstitutionId").isNull());
    }

    @Test
    void topologyEventsRetainTheirTypedFieldsAndVersionedMetadata() throws Exception {
        TopologyService service = new TopologyService(null, new ObjectMapper(), null);
        List<EventCase> events = List.of(
                new EventCase("topology.campus.created", "campus", "00000000-0000-0000-0000-000000000002",
                        Map.of("campusId", "00000000-0000-0000-0000-000000000002",
                                "institutionId", INSTITUTION_ID.toString(), "name", "Synthetic Campus", "active", true)),
                new EventCase("topology.department.created", "department", "00000000-0000-0000-0000-000000000003",
                        departmentData()),
                new EventCase("topology.relationship.created", "institution-relationship", "00000000-0000-0000-0000-000000000004",
                        Map.of("relationshipId", "00000000-0000-0000-0000-000000000004",
                                "institutionId", INSTITUTION_ID.toString(),
                                "relatedInstitutionId", "00000000-0000-0000-0000-000000000005",
                                "relationshipType", "AFFILIATED_WITH", "active", true)));

        for (EventCase eventCase : events) {
            String payload = service.eventPayload("00000000-0000-0000-0000-000000000020",
                    eventCase.type(), eventCase.subject(), UUID.fromString(eventCase.aggregateId()),
                    INSTITUTION_ID, authentication(), CORRELATION_ID, null, eventCase.data());
            JsonNode event = new ObjectMapper().readTree(payload);
            assertEquals("v1", event.get("schemaVersion").asText());
            assertEquals(SCHEMA, event.get("dataschema").asText());
            assertEquals(eventCase.type(), event.get("type").asText());
            assertEquals(eventCase.subject(), event.get("subject").asText());
            assertEquals(eventCase.data().keySet(), fieldNames(event.get("data")));
        }
    }

    private static Authentication authentication() {
        return Authentication.build("provider-admin", List.of("platform-super-admin"), Map.of("iss", "issuer"));
    }

    private static Map<String, Object> departmentData() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("departmentId", "00000000-0000-0000-0000-000000000003");
        data.put("institutionId", INSTITUTION_ID.toString());
        data.put("name", "Synthetic Department");
        data.put("active", true);
        data.put("campusId", null);
        return data;
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new HashSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private record EventCase(String type, String subject, String aggregateId, Map<String, Object> data) { }
}
