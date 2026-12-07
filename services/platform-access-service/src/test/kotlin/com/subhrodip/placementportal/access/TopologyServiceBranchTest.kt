package com.subhrodip.placementportal.access

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

internal class TopologyServiceBranchTest {
    @Test
    fun paginatesAllScopedCollectionsAndAuditsEachRead() {
        val db = Database()
        val service = service(db)
        db.rows = listOf(row(INSTITUTION), row(RELATED))
        val campuses = service.listCampuses(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null)
        val departments = service.listDepartments(ACTOR, INSTITUTION, 1, " ", REASON, CORRELATION, null)
        val relationships = service.listRelationships(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null)
        assertEquals(1, campuses.items().size)
        assertEquals(INSTITUTION.toString(), campuses.nextCursor())
        assertTrue(campuses.hasNext())
        assertEquals(INSTITUTION.toString(), departments.nextCursor())
        assertTrue(departments.hasNext())
        assertEquals(INSTITUTION.toString(), relationships.nextCursor())
        assertTrue(relationships.hasNext())
        assertEquals(3, db.auditCount)

        db.rows = listOf(row(RELATED))
        val lastCampus = service.listCampuses(ACTOR, INSTITUTION, 1, INSTITUTION.toString(), REASON, CORRELATION, null)
        val lastDepartment = service.listDepartments(ACTOR, INSTITUTION, 1, INSTITUTION.toString(), REASON, CORRELATION, null)
        val lastRelationship = service.listRelationships(ACTOR, INSTITUTION, 1, INSTITUTION.toString(), REASON, CORRELATION, null)
        assertFalse(lastCampus.hasNext())
        assertNull(lastCampus.nextCursor())
        assertEquals(RELATED, lastCampus.items().first().campusId())
        assertFalse(lastDepartment.hasNext())
        assertNull(lastDepartment.nextCursor())
        assertEquals(RELATED, lastDepartment.items().first().departmentId())
        assertFalse(lastRelationship.hasNext())
        assertNull(lastRelationship.nextCursor())
        assertEquals(RELATED, lastRelationship.items().first().relationshipId())
        assertEquals(INSTITUTION, db.lastListParameters[1])
        assertEquals(INSTITUTION, db.lastListParameters[2])
        assertEquals(2, db.lastListParameters[3])
    }

    @Test
    fun rejectsMalformedInputsBeforeDatabaseWork() {
        val db = Database()
        val service = service(db)
        for (limit in intArrayOf(0, 101)) {
            error(PlatformError.PAGINATION_INVALID) { service.listCampuses(ACTOR, INSTITUTION, limit, null, REASON, CORRELATION, null) }
            error(PlatformError.PAGINATION_INVALID) { service.listDepartments(ACTOR, INSTITUTION, limit, null, REASON, CORRELATION, null) }
            error(PlatformError.PAGINATION_INVALID) { service.listRelationships(ACTOR, INSTITUTION, limit, null, REASON, CORRELATION, null) }
        }
        error(PlatformError.INVALID_REQUEST) { service.listCampuses(ACTOR, null, 1, null, REASON, CORRELATION, null) }
        error(PlatformError.INVALID_CURSOR) { service.listDepartments(ACTOR, INSTITUTION, 1, "bad", REASON, CORRELATION, null) }
        error(PlatformError.INVALID_REQUEST) { service.createCampus(ACTOR, null, KEY, CORRELATION, null) }
        error(PlatformError.INVALID_REQUEST) { service.createDepartment(ACTOR, null, KEY, CORRELATION, null) }
        error(PlatformError.INVALID_REQUEST) { service.createRelationship(ACTOR, null, KEY, CORRELATION, null) }
        for (name in arrayOf(null, " ", "x".repeat(201))) {
            error(PlatformError.INVALID_REQUEST) { service.createCampus(ACTOR, campus(name), KEY, CORRELATION, null) }
        }
        for (key in arrayOf(null, "short", "x".repeat(129))) {
            error(PlatformError.IDEMPOTENCY_KEY_INVALID) { service.createCampus(ACTOR, campus("Synthetic"), key, CORRELATION, null) }
        }
        for (type in arrayOf(null, "INVALID")) {
            error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID) { service.createRelationship(ACTOR, relationship(type), KEY, CORRELATION, null) }
        }
        error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID) {
            service.createRelationship(
                ACTOR,
                RelationshipCommand(INSTITUTION, INSTITUTION, "AFFILIATED_WITH", true, REASON, "MFA_RECENT"),
                KEY,
                CORRELATION,
                null
            )
        }
        assertEquals(0, db.connections)
    }

    @Test
    fun commitsMutationAuditOutboxAndReplayWithoutDuplicatingWrites() {
        for (kind in listOf("campus", "department", "relationship")) {
            val db = Database()
            val service = service(db)
            val first = create(service, kind)
            assertFalse(duplicate(first))
            assertEquals(1, db.commits)
            assertEquals(1, db.auditCount)
            assertEquals(1, db.outboxCount)
            assertEquals(1, db.mutationCount)
            val replay = create(service, kind)
            assertTrue(duplicate(replay))
            assertEquals(firstResult(first), firstResult(replay))
            assertEquals(2, db.commits)
            assertEquals(1, db.mutationCount)
        }
    }

    @Test
    fun departmentAllowsOptionalCampusAndChecksProvidedCampusScope() {
        var db = Database()
        val service = service(db)
        val result = service.createDepartment(ACTOR, department(null), KEY, CORRELATION, " ")
        assertNull(result.department().campusId())
        assertEquals("Synthetic Department", result.department().name())
        assertEquals(0, db.campusLookups)

        db = Database()
        db.campusPresent = false
        val missingCampus = service(db)
        error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID) { missingCampus.createDepartment(ACTOR, department(RELATED), KEY, CORRELATION, null) }
        assertEquals(1, db.rollbacks)

        db = Database()
        db.campusActive = false
        val inactiveCampus = service(db)
        error(PlatformError.INSTITUTION_INACTIVE) { inactiveCampus.createDepartment(ACTOR, department(RELATED), KEY, CORRELATION, null) }
        assertEquals(1, db.rollbacks)
    }

    @Test
    fun rejectsMissingInactiveAndInvalidRelationshipAuthoritiesAtomically() {
        for (kind in listOf("campus", "department", "relationship")) {
            for (missing in booleanArrayOf(true, false)) {
                val db = Database()
                db.institutionPresent = !missing
                db.institutionActive = false
                error(if (missing) PlatformError.INSTITUTION_NOT_FOUND else PlatformError.INSTITUTION_INACTIVE) {
                    create(service(db), kind)
                }
                assertEquals(1, db.rollbacks)
                assertEquals(0, db.mutationCount)
            }
        }
        for (type in listOf("AFFILIATED_WITH", "OPERATING_AUTHORITY", "AWARDING_AUTHORITY")) {
            val db = Database()
            db.targetType = "OTHER"
            error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID) { service(db).createRelationship(ACTOR, relationship(type), KEY, CORRELATION, null) }
            assertEquals(1, db.rollbacks)
        }
        val db = Database()
        db.sourceType = "UNIVERSITY"
        error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID) { service(db).createRelationship(ACTOR, relationship("AFFILIATED_WITH"), KEY, CORRELATION, null) }
        for (type in listOf("OPERATING_AUTHORITY", "AWARDING_AUTHORITY")) {
            for (target in listOf("UNIVERSITY", "COLLEGE")) {
                val valid = Database()
                valid.targetType = target
                assertFalse(service(valid).createRelationship(ACTOR, relationship(type), KEY, CORRELATION, null).duplicate())
            }
        }
    }

    @Test
    fun rollsBackIdempotencyConflictsMissingClaimsAndIncompleteResults() {
        for (kind in listOf("campus", "department", "relationship")) {
            val conflict = Database()
            create(service(conflict), kind)
            conflict.hash = "different intent"
            error(PlatformError.IDEMPOTENCY_CONFLICT) { create(service(conflict), kind) }
            assertEquals(1, conflict.rollbacks)

            val missing = Database()
            missing.claimed = true
            error(PlatformError.DATABASE_UNAVAILABLE) { create(service(missing), kind) }
            assertEquals(1, missing.rollbacks)

            val incomplete = Database()
            incomplete.completeCount = 0
            error(PlatformError.DATABASE_UNAVAILABLE) { create(service(incomplete), kind) }
            assertEquals(1, incomplete.rollbacks)

            val invalidJson = Database()
            create(service(invalidJson), kind)
            invalidJson.resultJson = "{"
            error(PlatformError.UNEXPECTED_INTERNAL_ERROR) { create(service(invalidJson), kind) }
        }
    }

    @Test
    fun translatesDatabaseAndUnexpectedMutationFailuresAndFailsClosedOnAudit() {
        for (kind in listOf("campus", "department", "relationship")) {
            val sqlFailure = Database()
            sqlFailure.failure = SQLException("synthetic")
            error(PlatformError.DATABASE_UNAVAILABLE) { create(service(sqlFailure), kind) }
            assertEquals(1, sqlFailure.rollbacks)

            val runtimeFailure = Database()
            runtimeFailure.failure = IllegalStateException("synthetic")
            error(PlatformError.UNEXPECTED_INTERNAL_ERROR) { create(service(runtimeFailure), kind) }
            assertEquals(1, runtimeFailure.rollbacks)

            val unavailable = Database()
            unavailable.connectionFailure = true
            error(PlatformError.DATABASE_UNAVAILABLE) { create(service(unavailable), kind) }
        }
        val unavailable = Database()
        unavailable.connectionFailure = true
        val service = service(unavailable)
        error(PlatformError.DATABASE_UNAVAILABLE) { service.listDepartments(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null) }
        error(PlatformError.DATABASE_UNAVAILABLE) { service.listRelationships(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null) }
        val denied = assertThrows(PlatformException::class.java) {
            service.recordDenied(ACTOR, "synthetic", INSTITUTION, null, CORRELATION, null)
        }
        assertEquals(PlatformError.DATABASE_UNAVAILABLE, denied.error())

        val auditFailure = Database()
        auditFailure.failAudit = true
        error(PlatformError.DATABASE_UNAVAILABLE) { service(auditFailure).listCampuses(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null) }

        val audit = Database()
        service(audit).recordDenied(ACTOR, "synthetic", INSTITUTION, null, CORRELATION, null)
        service(audit).recordDenied(ACTOR, "synthetic", INSTITUTION, "x".repeat(501), CORRELATION, null)
        assertEquals(500, audit.auditReason!!.length)
    }

    @Test
    fun eventSerializationFailureUsesGovernedInternalError() {
        val broken = object : ObjectMapper() {
            override fun writeValueAsString(value: Any?): String {
                throw object : JsonProcessingException("synthetic") {}
            }
        }
        val dataSource = Database().source()
        val service = TopologyService(dataSource, broken, AuthorizationService(dataSource, "synthetic"))
        error(PlatformError.UNEXPECTED_INTERNAL_ERROR) {
            service.eventPayload("synthetic", "synthetic", "synthetic", INSTITUTION, INSTITUTION, ACTOR, CORRELATION, null, emptyMap())
        }
    }

    private class Database {
        var rows: List<Map<String, Any?>> = emptyList()
        val lastListParameters = HashMap<Int, Any?>()
        var connections: Int = 0
        var commits: Int = 0
        var rollbacks: Int = 0
        var mutationCount: Int = 0
        var auditCount: Int = 0
        var outboxCount: Int = 0
        var campusLookups: Int = 0
        var completeCount: Int = 1
        var claimed: Boolean = false
        var institutionPresent: Boolean = true
        var institutionActive: Boolean = true
        var campusPresent: Boolean = true
        var campusActive: Boolean = true
        var connectionFailure: Boolean = false
        var failAudit: Boolean = false
        var sourceType: String = "COLLEGE"
        var targetType: String = "UNIVERSITY"
        var hash: String? = null
        var resultJson: String? = null
        var auditReason: String? = null
        var failure: Exception? = null

        fun source(): DataSource {
            return proxy(DataSource::class.java) { method, _ ->
                if (method != "getConnection") throw UnsupportedOperationException(method)
                connections++
                if (connectionFailure) throw SQLException("synthetic")
                proxy(Connection::class.java) { operation, values ->
                    when (operation) {
                        "prepareStatement" -> statement(values!![0] as String)
                        "commit" -> {
                            commits++
                            null
                        }
                        "rollback" -> {
                            rollbacks++
                            null
                        }
                        "close", "setAutoCommit" -> null
                        else -> throw UnsupportedOperationException(operation)
                    }
                }
            }
        }

        fun statement(sql: String): PreparedStatement {
            val parameters = HashMap<Int, Any?>()
            return proxy(PreparedStatement::class.java) { method, args ->
                if (method.startsWith("set")) {
                    parameters[args!![0] as Int] = args[1]
                    return@proxy null
                }
                if (method == "close") return@proxy null
                if (method == "executeUpdate") {
                    when {
                        sql.startsWith("insert into idempotency_records") -> {
                            failure?.let { throw it }
                            if (claimed) return@proxy 0
                            claimed = true
                            hash = parameters[4] as String?
                        }
                        sql.startsWith("update idempotency_records") -> {
                            resultJson = parameters[1] as String?
                            return@proxy completeCount
                        }
                        sql.contains("insert into audit_records") -> {
                            if (failAudit) throw SQLException("synthetic")
                            auditCount++
                            auditReason = parameters[8] as String?
                        }
                        sql.contains("insert into outbox_events") -> outboxCount++
                        else -> mutationCount++
                    }
                    return@proxy 1
                }
                if (method == "executeQuery") {
                    val result: List<Map<String, Any?>> = when {
                        sql.startsWith("select intent_hash") ->
                            if (resultJson == null) emptyList() else listOf(mapOf("intent_hash" to hash, "result_json" to resultJson))
                        sql.startsWith("select active from institutions") ->
                            if (institutionPresent) listOf(mapOf("active" to institutionActive)) else emptyList()
                        sql.startsWith("select active from campuses") -> {
                            campusLookups++
                            if (campusPresent) listOf(mapOf("active" to campusActive)) else emptyList()
                        }
                        sql.startsWith("select institution_id, type") ->
                            if (institutionPresent) {
                                listOf(
                                    mapOf("institution_id" to INSTITUTION, "type" to sourceType, "active" to institutionActive),
                                    mapOf("institution_id" to RELATED, "type" to targetType, "active" to institutionActive)
                                )
                            } else {
                                emptyList()
                            }
                        else -> {
                            lastListParameters.clear()
                            lastListParameters.putAll(parameters)
                            rows
                        }
                    }
                    return@proxy results(result)
                }
                throw UnsupportedOperationException(method)
            }
        }

        fun results(rows: List<Map<String, Any?>>): ResultSet {
            var index = -1
            return proxy(ResultSet::class.java) { method, args ->
                when (method) {
                    "next" -> ++index < rows.size
                    "getObject", "getString", "getBoolean" -> rows[index][args!![0] as String]
                    "close" -> null
                    else -> throw UnsupportedOperationException(method)
                }
            }
        }
    }

    companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val RELATED = UUID.fromString("00000000-0000-0000-0000-000000000002")
        private val CORRELATION = UUID.fromString("00000000-0000-0000-0000-000000000010")
        private val ACTOR = Authentication.build("synthetic-admin", emptyList(), mapOf("iss" to "synthetic-issuer"))
        private const val REASON = "synthetic topology test"
        private const val KEY = "synthetic-key"

        private fun service(db: Database): TopologyService {
            val authorized = object : AuthorizationService(db.source(), "synthetic") {
                override fun requireInstitutionRead(authentication: Authentication, institutionId: UUID?, reason: String?) {}
                override fun requireInstitutionMutation(authentication: Authentication, institutionId: UUID?, reason: String?) {}
                override fun requireRelationshipMutation(
                    authentication: Authentication,
                    institutionId: UUID?,
                    relatedInstitutionId: UUID?,
                    reason: String?
                ) {}
            }
            return TopologyService(db.source(), ObjectMapper(), authorized)
        }

        private fun campus(name: String?): CampusCommand =
            CampusCommand(INSTITUTION, name, true, REASON, "MFA_RECENT")

        private fun department(campus: UUID?): DepartmentCommand =
            DepartmentCommand(INSTITUTION, campus, " Synthetic Department ", true, REASON, "MFA_RECENT")

        private fun relationship(type: String?): RelationshipCommand =
            RelationshipCommand(INSTITUTION, RELATED, type, true, REASON, "MFA_RECENT")

        private fun create(service: TopologyService, kind: String): Any {
            return when (kind) {
                "campus" -> service.createCampus(
                    ACTOR,
                    campus(" Synthetic Campus "),
                    KEY,
                    CORRELATION,
                    "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
                )
                "department" -> service.createDepartment(ACTOR, department(RELATED), KEY, CORRELATION, null)
                else -> service.createRelationship(ACTOR, relationship("AFFILIATED_WITH"), KEY, CORRELATION, null)
            }
        }

        private fun duplicate(value: Any): Boolean = when (value) {
            is TopologyService.CreateCampusResult -> value.duplicate()
            is TopologyService.CreateDepartmentResult -> value.duplicate()
            else -> (value as TopologyService.CreateRelationshipResult).duplicate()
        }

        private fun firstResult(value: Any): Any = when (value) {
            is TopologyService.CreateCampusResult -> value.campus()
            is TopologyService.CreateDepartmentResult -> value.department()
            else -> (value as TopologyService.CreateRelationshipResult).relationship()
        }

        private fun error(expected: PlatformError, action: () -> Any?) {
            assertEquals(expected, assertThrows(PlatformException::class.java) { action() }.error())
        }

        private fun row(id: UUID): Map<String, Any?> = mapOf(
            "campus_id" to id,
            "department_id" to id,
            "relationship_id" to id,
            "institution_id" to INSTITUTION,
            "related_institution_id" to RELATED,
            "name" to "Synthetic",
            "active" to true,
            "relationship_type" to "AFFILIATED_WITH"
        )

        private fun <T> proxy(type: Class<T>, invocation: (String, Array<Any?>?) -> Any?): T {
            return type.cast(
                Proxy.newProxyInstance(
                    TopologyServiceBranchTest::class.java.classLoader,
                    arrayOf(type)
                ) { _, method, args -> invocation(method.name, args) }
            )
        }
    }
}
