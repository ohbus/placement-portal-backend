package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.http.HttpResponse
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.UUID

internal class TopologyControllerBranchTest {
    @Test
    fun returnsEachScopedPageAndCreatedResource() {
        val service = StubService()
        val controller = TopologyController(service)
        assertSame(service.campuses, list(controller, "campus", CORRELATION).body())
        assertSame(service.departments, list(controller, "department", CORRELATION).body())
        assertSame(service.relationships, list(controller, "relationship", CORRELATION).body())
        for (kind in listOf("campus", "department", "relationship")) {
            val response = create(controller, kind, CORRELATION, "MFA_RECENT", missing = false)
            assertEquals(201, response.code())
            val expected = when (kind) {
                "campus" -> CAMPUS
                "department" -> DEPARTMENT
                else -> RELATIONSHIP
            }
            assertSame(expected, response.body())
        }
        assertEquals(6, service.calls)
    }

    @Test
    fun rejectsMalformedContextAndMissingAssuranceBeforeServiceInvocation() {
        val service = StubService()
        val controller = TopologyController(service)
        for (kind in listOf("campus", "department", "relationship")) {
            assertEquals(400, list(controller, kind, "bad").code())
            assertEquals(400, create(controller, kind, "bad", "MFA_RECENT", missing = false).code())
            assertEquals(400, create(controller, kind, CORRELATION, null, missing = true).code())
            assertEquals(400, create(controller, kind, CORRELATION, null, missing = false).code())
        }
        assertEquals(0, service.calls)
    }

    @Test
    fun auditsAuthorizationDenialsExceptInvalidIdentityAndInvalidRequest() {
        for (error in listOf(
            PlatformError.AUTHORIZATION_DENIED,
            PlatformError.INVALID_TOKEN,
            PlatformError.INVALID_REQUEST
        )) {
            val service = StubService()
            service.failure = AuthorizationService.AccessDeniedException(error)
            val response = list(TopologyController(service), "campus", CORRELATION)
            assertEquals(error.status().code, response.code())
            assertEquals("application/problem+json", response.contentType.orElseThrow().toString())
            assertEquals(if (error == PlatformError.AUTHORIZATION_DENIED) 1 else 0, service.denials)
        }
    }

    @Test
    fun mapsGovernedServiceFailureForReadsAndCommands() {
        val service = StubService()
        service.failure = PlatformException(PlatformError.DATABASE_UNAVAILABLE)
        val controller = TopologyController(service)
        for (kind in listOf("campus", "department", "relationship")) {
            assertEquals(503, list(controller, kind, CORRELATION).code())
            assertEquals(503, create(controller, kind, CORRELATION, "MFA_RECENT", missing = false).code())
        }
        assertEquals(0, service.denials)
    }

    @Test
    fun deserializesTopologyAndInstitutionCommandsFromJson() {
        val mapper = Jackson2ObjectMapperFactory().objectMapper()
        val institution = mapper.readValue(
            """{"name":"Synthetic University","type":"UNIVERSITY","awardingInstitutionId":null,"reason":"support","mfaAssurance":"MFA_RECENT"}""",
            InstitutionCommand::class.java
        )
        assertEquals(
            InstitutionCommand("Synthetic University", "UNIVERSITY", null, "support", "MFA_RECENT"),
            institution
        )

        val campus = mapper.readValue(
            """{"institutionId":"$INSTITUTION","name":"North Campus","active":true,"reason":"support","mfaAssurance":"MFA_RECENT"}""",
            CampusCommand::class.java
        )
        assertEquals(CampusCommand(INSTITUTION, "North Campus", true, "support", "MFA_RECENT"), campus)

        val department = mapper.readValue(
            """{"institutionId":"$INSTITUTION","campusId":"$RELATED","name":"Computer Science","active":true,"reason":"support","mfaAssurance":"MFA_RECENT"}""",
            DepartmentCommand::class.java
        )
        assertEquals(
            DepartmentCommand(INSTITUTION, RELATED, "Computer Science", true, "support", "MFA_RECENT"),
            department
        )

        val relationship = mapper.readValue(
            """{"institutionId":"$INSTITUTION","relatedInstitutionId":"$RELATED","relationshipType":"AFFILIATED_WITH","active":true,"reason":"support","mfaAssurance":"MFA_RECENT"}""",
            RelationshipCommand::class.java
        )
        assertEquals(
            RelationshipCommand(INSTITUTION, RELATED, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
            relationship
        )
    }

    private class StubService : TopologyService(
        AuditJdbcFixture().dataSource(),
        ObjectMapper(),
        AuthorizationService(AuditJdbcFixture().dataSource(), "synthetic")
    ) {
        val campuses = CampusPage(listOf(CAMPUS), 25, null, false)
        val departments = DepartmentPage(listOf(DEPARTMENT), 25, null, false)
        val relationships = RelationshipPage(listOf(RELATIONSHIP), 25, null, false)
        var calls: Int = 0
        var denials: Int = 0
        var failure: RuntimeException? = null

        private fun invoke(institutionId: UUID, correlationId: UUID) {
            assertEquals(INSTITUTION, institutionId)
            assertEquals(UUID.fromString(CORRELATION), correlationId)
            calls++
            failure?.let { throw it }
        }

        override fun listCampuses(
            authentication: Authentication,
            institutionId: UUID?,
            requestedLimit: Int,
            cursor: String?,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ): CampusPage {
            invoke(institutionId!!, correlationId)
            return campuses
        }

        override fun listDepartments(
            authentication: Authentication,
            institutionId: UUID?,
            requestedLimit: Int,
            cursor: String?,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ): DepartmentPage {
            invoke(institutionId!!, correlationId)
            return departments
        }

        override fun listRelationships(
            authentication: Authentication,
            institutionId: UUID?,
            requestedLimit: Int,
            cursor: String?,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ): RelationshipPage {
            invoke(institutionId!!, correlationId)
            return relationships
        }

        override fun createCampus(
            authentication: Authentication,
            command: CampusCommand?,
            idempotencyKey: String?,
            correlationId: UUID,
            traceparent: String?
        ): CreateCampusResult {
            invoke(command!!.institutionId!!, correlationId)
            return CreateCampusResult(CAMPUS, false)
        }

        override fun createDepartment(
            authentication: Authentication,
            command: DepartmentCommand?,
            idempotencyKey: String?,
            correlationId: UUID,
            traceparent: String?
        ): CreateDepartmentResult {
            invoke(command!!.institutionId!!, correlationId)
            return CreateDepartmentResult(DEPARTMENT, false)
        }

        override fun createRelationship(
            authentication: Authentication,
            command: RelationshipCommand?,
            idempotencyKey: String?,
            correlationId: UUID,
            traceparent: String?
        ): CreateRelationshipResult {
            invoke(command!!.institutionId!!, correlationId)
            return CreateRelationshipResult(RELATIONSHIP, false)
        }

        override fun recordDenied(
            authentication: Authentication,
            action: String,
            institutionId: UUID?,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ) {
            assertEquals("topology.campus.list", action)
            assertEquals(REASON, reason)
            assertEquals(INSTITUTION, institutionId)
            denials++
        }
    }

    companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val RELATED = UUID.fromString("00000000-0000-0000-0000-000000000002")
        private const val CORRELATION = "00000000-0000-0000-0000-000000000010"
        private const val TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        private const val REASON = "synthetic topology test"
        private val CAMPUS = Campus(RELATED, INSTITUTION, "Synthetic campus", true)
        private val DEPARTMENT = Department(RELATED, INSTITUTION, null, "Synthetic department", true)
        private val RELATIONSHIP = AffiliationRelationship(RELATED, INSTITUTION, RELATED, "AFFILIATED_WITH", true)
        private val DUMMY_AUTH = Authentication.build("synthetic-actor")

        private fun list(controller: TopologyController, kind: String, correlation: String): HttpResponse<*> {
            return when (kind) {
                "campus" -> controller.listCampuses(DUMMY_AUTH, INSTITUTION, 25, null, REASON, correlation, TRACE)
                "department" -> controller.listDepartments(DUMMY_AUTH, INSTITUTION, 25, null, REASON, correlation, TRACE)
                else -> controller.listRelationships(DUMMY_AUTH, INSTITUTION, 25, null, REASON, correlation, TRACE)
            }
        }

        private fun create(
            controller: TopologyController,
            kind: String,
            correlation: String,
            mfa: String?,
            missing: Boolean
        ): HttpResponse<*> {
            return when (kind) {
                "campus" -> controller.createCampus(
                    DUMMY_AUTH,
                    if (missing) null else CampusCommand(INSTITUTION, CAMPUS.name(), true, REASON, mfa),
                    "synthetic-key",
                    correlation,
                    TRACE
                )

                "department" -> controller.createDepartment(
                    DUMMY_AUTH,
                    if (missing) null else DepartmentCommand(INSTITUTION, null, DEPARTMENT.name(), true, REASON, mfa),
                    "synthetic-key",
                    correlation,
                    TRACE
                )

                else -> controller.createRelationship(
                    DUMMY_AUTH,
                    if (missing) null else RelationshipCommand(INSTITUTION, RELATED, "AFFILIATED_WITH", true, REASON, mfa),
                    "synthetic-key",
                    correlation,
                    TRACE
                )
            }
        }
    }
}
