package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

internal class TopologyEventContractTest {
    @Test
    fun institutionEventRetainsTypedAwardingField() {
        val dataSource = AuditJdbcFixture().dataSource()
        val service = InstitutionService(dataSource, ObjectMapper(), AuthorizationService(dataSource, "synthetic"))
        val payload = service.eventPayload(
            "00000000-0000-0000-0000-000000000011",
            Institution(INSTITUTION_ID, "Synthetic University", "UNIVERSITY", null, true),
            authentication(),
            CORRELATION_ID,
            CORRELATION_ID,
            null
        )

        val event = ObjectMapper().readTree(payload)
        assertEquals(SCHEMA, event.get("dataschema").asText())
        assertEquals(
            setOf("institutionId", "name", "type", "awardingInstitutionId", "active"),
            fieldNames(event.get("data"))
        )
        assertTrue(event.get("data").get("awardingInstitutionId").isNull)
    }

    @Test
    fun topologyEventsRetainTheirTypedFieldsAndVersionedMetadata() {
        val dataSource = AuditJdbcFixture().dataSource()
        val service = TopologyService(dataSource, ObjectMapper(), AuthorizationService(dataSource, "synthetic"))
        val events = listOf(
            EventCase(
                "topology.campus.created",
                "campus",
                "00000000-0000-0000-0000-000000000002",
                mapOf(
                    "campusId" to "00000000-0000-0000-0000-000000000002",
                    "institutionId" to INSTITUTION_ID.toString(),
                    "name" to "Synthetic Campus",
                    "active" to true
                )
            ),
            EventCase(
                "topology.department.created",
                "department",
                "00000000-0000-0000-0000-000000000003",
                departmentData()
            ),
            EventCase(
                "topology.relationship.created",
                "institution-relationship",
                "00000000-0000-0000-0000-000000000004",
                mapOf(
                    "relationshipId" to "00000000-0000-0000-0000-000000000004",
                    "institutionId" to INSTITUTION_ID.toString(),
                    "relatedInstitutionId" to "00000000-0000-0000-0000-000000000005",
                    "relationshipType" to "AFFILIATED_WITH",
                    "active" to true
                )
            )
        )

        for (eventCase in events) {
            val payload = service.eventPayload(
                "00000000-0000-0000-0000-000000000020",
                eventCase.type,
                eventCase.subject,
                UUID.fromString(eventCase.aggregateId),
                INSTITUTION_ID,
                authentication(),
                CORRELATION_ID,
                null,
                eventCase.data
            )
            val event = ObjectMapper().readTree(payload)
            assertEquals("v1", event.get("schemaVersion").asText())
            assertEquals(SCHEMA, event.get("dataschema").asText())
            assertEquals(eventCase.type, event.get("type").asText())
            assertEquals(eventCase.subject, event.get("subject").asText())
            assertEquals(eventCase.data.keys, fieldNames(event.get("data")))
        }
    }

    private data class EventCase(
        val type: String,
        val subject: String,
        val aggregateId: String,
        val data: Map<String, Any?>
    )

    companion object {
        private const val SCHEMA =
            "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json"
        private val INSTITUTION_ID = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000010")

        private fun authentication(): Authentication =
            Authentication.build("provider-admin", listOf("platform-super-admin"), mapOf("iss" to "issuer"))

        private fun departmentData(): Map<String, Any?> {
            val data = LinkedHashMap<String, Any?>()
            data["departmentId"] = "00000000-0000-0000-0000-000000000003"
            data["institutionId"] = INSTITUTION_ID.toString()
            data["name"] = "Synthetic Department"
            data["active"] = true
            data["campusId"] = null
            return data
        }

        private fun fieldNames(node: JsonNode): Set<String> {
            val names = HashSet<String>()
            node.fieldNames().forEachRemaining(names::add)
            return names
        }
    }
}
