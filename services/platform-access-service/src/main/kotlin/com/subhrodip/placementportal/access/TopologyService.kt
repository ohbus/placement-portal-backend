package com.subhrodip.placementportal.access

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

@Singleton
open class TopologyService(
    private val dataSource: DataSource,
    private val objectMapper: ObjectMapper,
    private val authorizationService: AuthorizationService
) {
    @Transactional
    open fun listCampuses(
        authentication: Authentication,
        institutionId: UUID?,
        requestedLimit: Int,
        cursor: String?,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ): CampusPage {
        validateScope(institutionId)
        validateLimit(requestedLimit)
        authorizationService.requireInstitutionRead(authentication, institutionId, reason)
        val after = parseCursor(cursor)
        val sql = if (after == null) {
            "select campus_id, institution_id, name, active from campuses where institution_id = ? order by campus_id limit ?"
        } else {
            "select campus_id, institution_id, name, active from campuses where institution_id = ? and campus_id > ? order by campus_id limit ?"
        }
        val items = ArrayList<Campus>()
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    statement.setObject(1, institutionId)
                    if (after == null) {
                        statement.setInt(2, requestedLimit + 1)
                    } else {
                        statement.setObject(2, after)
                        statement.setInt(3, requestedLimit + 1)
                    }
                    statement.executeQuery().use { resultSet ->
                        while (resultSet.next()) {
                            items.add(
                                Campus(
                                    resultSet.getObject("campus_id", UUID::class.java),
                                    resultSet.getObject("institution_id", UUID::class.java),
                                    resultSet.getString("name"),
                                    resultSet.getBoolean("active")
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
        recordListAudit(authentication, institutionId, "topology.campus.list", reason, correlationId, traceparent)
        return campusPage(items, requestedLimit)
    }

    @Transactional
    open fun listDepartments(
        authentication: Authentication,
        institutionId: UUID?,
        requestedLimit: Int,
        cursor: String?,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ): DepartmentPage {
        validateScope(institutionId)
        validateLimit(requestedLimit)
        authorizationService.requireInstitutionRead(authentication, institutionId, reason)
        val after = parseCursor(cursor)
        val sql = if (after == null) {
            "select department_id, institution_id, campus_id, name, active from departments where institution_id = ? order by department_id limit ?"
        } else {
            "select department_id, institution_id, campus_id, name, active from departments where institution_id = ? and department_id > ? order by department_id limit ?"
        }
        val items = ArrayList<Department>()
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    statement.setObject(1, institutionId)
                    if (after == null) {
                        statement.setInt(2, requestedLimit + 1)
                    } else {
                        statement.setObject(2, after)
                        statement.setInt(3, requestedLimit + 1)
                    }
                    statement.executeQuery().use { resultSet ->
                        while (resultSet.next()) {
                            items.add(
                                Department(
                                    resultSet.getObject("department_id", UUID::class.java),
                                    resultSet.getObject("institution_id", UUID::class.java),
                                    resultSet.getObject("campus_id", UUID::class.java),
                                    resultSet.getString("name"),
                                    resultSet.getBoolean("active")
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
        recordListAudit(authentication, institutionId, "topology.department.list", reason, correlationId, traceparent)
        return departmentPage(items, requestedLimit)
    }

    @Transactional
    open fun listRelationships(
        authentication: Authentication,
        institutionId: UUID?,
        requestedLimit: Int,
        cursor: String?,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ): RelationshipPage {
        validateScope(institutionId)
        validateLimit(requestedLimit)
        authorizationService.requireInstitutionRead(authentication, institutionId, reason)
        val after = parseCursor(cursor)
        val sql = if (after == null) {
            "select relationship_id, institution_id, related_institution_id, relationship_type, active from institution_relationships where institution_id = ? order by relationship_id limit ?"
        } else {
            "select relationship_id, institution_id, related_institution_id, relationship_type, active from institution_relationships where institution_id = ? and relationship_id > ? order by relationship_id limit ?"
        }
        val items = ArrayList<AffiliationRelationship>()
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    statement.setObject(1, institutionId)
                    if (after == null) {
                        statement.setInt(2, requestedLimit + 1)
                    } else {
                        statement.setObject(2, after)
                        statement.setInt(3, requestedLimit + 1)
                    }
                    statement.executeQuery().use { resultSet ->
                        while (resultSet.next()) {
                            items.add(readRelationship(resultSet))
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
        recordListAudit(authentication, institutionId, "topology.relationship.list", reason, correlationId, traceparent)
        return relationshipPage(items, requestedLimit)
    }

    @Transactional
    open fun createCampus(
        authentication: Authentication,
        command: CampusCommand?,
        idempotencyKey: String?,
        correlationId: UUID,
        traceparent: String?
    ): CreateCampusResult {
        if (command == null) throw PlatformException(PlatformError.INVALID_REQUEST)
        validateMfaAssurance(command.mfaAssurance)
        validateScope(command.institutionId)
        validateName(command.name)
        val institutionId = command.institutionId!!
        authorizationService.requireInstitutionMutation(authentication, institutionId, command.reason)
        requireIdempotencyKey(idempotencyKey)
        val campusId = UUID.randomUUID()
        val campus = Campus(campusId, institutionId, command.name!!.trim(), command.active)
        val intentHash = PersistenceSupport.fingerprint(
            institutionId,
            campus.name(),
            campus.active(),
            command.reason,
            command.mfaAssurance
        )
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val claim = claimIdempotency(
                        connection,
                        "topology.campus.create",
                        institutionId,
                        idempotencyKey!!,
                        intentHash
                    )
                    if (!claim.claimed) {
                        connection.commit()
                        return CreateCampusResult(readJson(claim.resultJson!!, Campus::class.java), true)
                    }
                    requireActiveInstitution(connection, institutionId)
                    insertCampus(connection, campus)
                    val eventId = UUID.randomUUID().toString()
                    PersistenceSupport.insertOutbox(
                        connection,
                        eventId,
                        "topology.campus.v1",
                        campusId.toString(),
                        eventPayload(
                            eventId,
                            "topology.campus.created",
                            "campus",
                            campusId,
                            campus.institutionId(),
                            authentication,
                            correlationId,
                            traceparent,
                            mapOf(
                                "campusId" to campusId.toString(),
                                "institutionId" to campus.institutionId().toString(),
                                "name" to campus.name(),
                                "active" to campus.active()
                            )
                        ),
                        correlationId,
                        traceparent
                    )
                    insertAudit(
                        connection,
                        authentication,
                        campus.institutionId(),
                        campusId,
                        "topology.campus.create",
                        "SUCCESS",
                        command.reason,
                        correlationId,
                        traceparent
                    )
                    completeIdempotency(
                        connection,
                        "topology.campus.create",
                        institutionId,
                        idempotencyKey,
                        writeJson(campus)
                    )
                    connection.commit()
                    return CreateCampusResult(campus, false)
                } catch (e: SQLException) {
                    connection.rollback()
                    throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
                } catch (e: RuntimeException) {
                    connection.rollback()
                    if (e is PlatformException) throw e
                    throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    @Transactional
    open fun createDepartment(
        authentication: Authentication,
        command: DepartmentCommand?,
        idempotencyKey: String?,
        correlationId: UUID,
        traceparent: String?
    ): CreateDepartmentResult {
        if (command == null) throw PlatformException(PlatformError.INVALID_REQUEST)
        validateMfaAssurance(command.mfaAssurance)
        validateScope(command.institutionId)
        validateName(command.name)
        val institutionId = command.institutionId!!
        authorizationService.requireInstitutionMutation(authentication, institutionId, command.reason)
        requireIdempotencyKey(idempotencyKey)
        val departmentId = UUID.randomUUID()
        val department = Department(
            departmentId,
            institutionId,
            command.campusId,
            command.name!!.trim(),
            command.active
        )
        val intentHash = PersistenceSupport.fingerprint(
            institutionId,
            command.campusId,
            department.name(),
            department.active(),
            command.reason,
            command.mfaAssurance
        )
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val claim = claimIdempotency(
                        connection,
                        "topology.department.create",
                        institutionId,
                        idempotencyKey!!,
                        intentHash
                    )
                    if (!claim.claimed) {
                        connection.commit()
                        return CreateDepartmentResult(readJson(claim.resultJson!!, Department::class.java), true)
                    }
                    requireActiveInstitution(connection, institutionId)
                    requireCampusScope(connection, institutionId, command.campusId)
                    insertDepartment(connection, department)
                    val eventId = UUID.randomUUID().toString()
                    val departmentData = LinkedHashMap<String, Any?>()
                    departmentData["departmentId"] = departmentId.toString()
                    departmentData["institutionId"] = department.institutionId().toString()
                    departmentData["name"] = department.name()
                    departmentData["active"] = department.active()
                    departmentData["campusId"] = department.campusId()?.toString()
                    PersistenceSupport.insertOutbox(
                        connection,
                        eventId,
                        "topology.department.v1",
                        departmentId.toString(),
                        eventPayload(
                            eventId,
                            "topology.department.created",
                            "department",
                            departmentId,
                            department.institutionId(),
                            authentication,
                            correlationId,
                            traceparent,
                            departmentData
                        ),
                        correlationId,
                        traceparent
                    )
                    insertAudit(
                        connection,
                        authentication,
                        department.institutionId(),
                        departmentId,
                        "topology.department.create",
                        "SUCCESS",
                        command.reason,
                        correlationId,
                        traceparent
                    )
                    completeIdempotency(
                        connection,
                        "topology.department.create",
                        institutionId,
                        idempotencyKey,
                        writeJson(department)
                    )
                    connection.commit()
                    return CreateDepartmentResult(department, false)
                } catch (e: SQLException) {
                    connection.rollback()
                    throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
                } catch (e: RuntimeException) {
                    connection.rollback()
                    if (e is PlatformException) throw e
                    throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    @Transactional
    open fun createRelationship(
        authentication: Authentication,
        command: RelationshipCommand?,
        idempotencyKey: String?,
        correlationId: UUID,
        traceparent: String?
    ): CreateRelationshipResult {
        if (command == null) throw PlatformException(PlatformError.INVALID_REQUEST)
        validateMfaAssurance(command.mfaAssurance)
        validateScope(command.institutionId)
        validateScope(command.relatedInstitutionId)
        val institutionId = command.institutionId!!
        val relatedInstitutionId = command.relatedInstitutionId!!
        val relationshipType = command.relationshipType
        if (institutionId == relatedInstitutionId ||
            relationshipType == null ||
            relationshipType !in RELATIONSHIP_TYPES
        ) {
            throw PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID)
        }
        authorizationService.requireRelationshipMutation(
            authentication,
            institutionId,
            relatedInstitutionId,
            command.reason
        )
        requireIdempotencyKey(idempotencyKey)
        val relationshipId = UUID.randomUUID()
        val relationship = AffiliationRelationship(
            relationshipId,
            institutionId,
            relatedInstitutionId,
            relationshipType,
            command.active
        )
        val intentHash = PersistenceSupport.fingerprint(
            institutionId,
            relatedInstitutionId,
            relationshipType,
            command.active,
            command.reason,
            command.mfaAssurance
        )
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val claim = claimIdempotency(
                        connection,
                        "topology.relationship.create",
                        institutionId,
                        idempotencyKey!!,
                        intentHash
                    )
                    if (!claim.claimed) {
                        connection.commit()
                        return CreateRelationshipResult(
                            readJson(claim.resultJson!!, AffiliationRelationship::class.java),
                            true
                        )
                    }
                    validateRelationship(connection, relationship)
                    insertRelationship(connection, relationship)
                    val eventId = UUID.randomUUID().toString()
                    PersistenceSupport.insertOutbox(
                        connection,
                        eventId,
                        "topology.relationship.v1",
                        relationshipId.toString(),
                        eventPayload(
                            eventId,
                            "topology.relationship.created",
                            "institution-relationship",
                            relationshipId,
                            relationship.institutionId(),
                            authentication,
                            correlationId,
                            traceparent,
                            mapOf(
                                "relationshipId" to relationshipId.toString(),
                                "institutionId" to relationship.institutionId().toString(),
                                "relatedInstitutionId" to relationship.relatedInstitutionId().toString(),
                                "relationshipType" to relationship.relationshipType(),
                                "active" to relationship.active()
                            )
                        ),
                        correlationId,
                        traceparent
                    )
                    insertAudit(
                        connection,
                        authentication,
                        relationship.institutionId(),
                        relationshipId,
                        "topology.relationship.create",
                        "SUCCESS",
                        command.reason,
                        correlationId,
                        traceparent
                    )
                    completeIdempotency(
                        connection,
                        "topology.relationship.create",
                        institutionId,
                        idempotencyKey,
                        writeJson(relationship)
                    )
                    connection.commit()
                    return CreateRelationshipResult(relationship, false)
                } catch (e: SQLException) {
                    connection.rollback()
                    throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
                } catch (e: RuntimeException) {
                    connection.rollback()
                    if (e is PlatformException) throw e
                    throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    @Transactional(Transactional.TxType.REQUIRES_NEW)
    open fun recordDenied(
        authentication: Authentication,
        action: String,
        institutionId: UUID?,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ) {
        authorizationService.principal(authentication)
        try {
            dataSource.connection.use { connection ->
                insertAudit(connection, authentication, institutionId, null, action, "DENIED", reason, correlationId, traceparent)
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    private fun recordListAudit(
        authentication: Authentication,
        institutionId: UUID?,
        action: String,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ) {
        try {
            dataSource.connection.use { connection ->
                insertAudit(
                    connection,
                    authentication,
                    institutionId,
                    null,
                    action,
                    "SUCCESS",
                    reason,
                    correlationId,
                    traceparent
                )
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    internal open fun eventPayload(
        eventId: String,
        type: String,
        subject: String,
        aggregateId: UUID,
        institutionId: UUID,
        authentication: Authentication,
        correlationId: UUID,
        traceparent: String?,
        data: Map<String, Any?>
    ): String {
        val event = LinkedHashMap<String, Any?>()
        event["specversion"] = "1.0"
        event["id"] = eventId
        event["type"] = type
        event["source"] = "platform-access-service"
        event["time"] = Instant.now().toString()
        event["subject"] = subject
        event["schemaVersion"] = "v1"
        event["aggregateId"] = aggregateId.toString()
        event["institutionId"] = institutionId.toString()
        event["actorId"] = authentication.name
        event["correlationId"] = correlationId.toString()
        event["causationId"] = correlationId.toString()
        event["datacontenttype"] = "application/json"
        event["dataschema"] = TOPOLOGY_EVENT_SCHEMA
        if (!traceparent.isNullOrBlank()) {
            event["traceparent"] = traceparent
        }
        event["data"] = data
        return try {
            objectMapper.writeValueAsString(event)
        } catch (e: JsonProcessingException) {
            throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
        }
    }

    private fun writeJson(value: Any): String {
        return try {
            objectMapper.writeValueAsString(value)
        } catch (e: JsonProcessingException) {
            throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
        }
    }

    private fun <T> readJson(value: String, type: Class<T>): T {
        return try {
            objectMapper.readValue(value, type)
        } catch (e: JsonProcessingException) {
            throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
        }
    }

    data class CreateCampusResult(val campus: Campus, val duplicate: Boolean) {
        fun campus(): Campus = campus
        fun duplicate(): Boolean = duplicate
    }

    data class CreateDepartmentResult(val department: Department, val duplicate: Boolean) {
        fun department(): Department = department
        fun duplicate(): Boolean = duplicate
    }

    data class CreateRelationshipResult(val relationship: AffiliationRelationship, val duplicate: Boolean) {
        fun relationship(): AffiliationRelationship = relationship
        fun duplicate(): Boolean = duplicate
    }

    private data class IdempotencyClaim(val claimed: Boolean, val resultJson: String?)

    companion object {
        private const val MAX_PAGE_SIZE = 100
        private const val TOPOLOGY_EVENT_SCHEMA =
            "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json"
        private val RELATIONSHIP_TYPES = setOf("AFFILIATED_WITH", "OPERATING_AUTHORITY", "AWARDING_AUTHORITY")

        private fun validateScope(institutionId: UUID?) {
            if (institutionId == null) throw PlatformException(PlatformError.INVALID_REQUEST)
        }

        internal fun validateMfaAssurance(mfaAssurance: String?) {
            if (!TopologyCommandBoundary.hasRecentMfa(mfaAssurance)) {
                throw PlatformException(PlatformError.MFA_REQUIRED)
            }
        }

        private fun validateName(name: String?) {
            if (name.isNullOrBlank() || name.length > 200) {
                throw PlatformException(PlatformError.INVALID_REQUEST)
            }
        }

        private fun validateLimit(limit: Int) {
            if (limit < 1 || limit > MAX_PAGE_SIZE) throw PlatformException(PlatformError.PAGINATION_INVALID)
        }

        private fun requireIdempotencyKey(key: String?) {
            if (key == null || key.length < 8 || key.length > 128) {
                throw PlatformException(PlatformError.IDEMPOTENCY_KEY_INVALID)
            }
        }

        private fun parseCursor(cursor: String?): UUID? {
            if (cursor.isNullOrBlank()) return null
            return try {
                UUID.fromString(cursor)
            } catch (_: IllegalArgumentException) {
                throw PlatformException(PlatformError.INVALID_CURSOR)
            }
        }

        private fun requireActiveInstitution(connection: Connection, institutionId: UUID) {
            connection.prepareStatement("select active from institutions where institution_id = ?")
                .use { statement ->
                    statement.setObject(1, institutionId)
                    statement.executeQuery().use { resultSet ->
                        if (!resultSet.next()) throw PlatformException(PlatformError.INSTITUTION_NOT_FOUND)
                        if (!resultSet.getBoolean("active")) throw PlatformException(PlatformError.INSTITUTION_INACTIVE)
                    }
                }
        }

        private fun requireCampusScope(connection: Connection, institutionId: UUID, campusId: UUID?) {
            if (campusId == null) return
            connection.prepareStatement("select active from campuses where campus_id = ? and institution_id = ?")
                .use { statement ->
                    statement.setObject(1, campusId)
                    statement.setObject(2, institutionId)
                    statement.executeQuery().use { resultSet ->
                        if (!resultSet.next()) throw PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID)
                        if (!resultSet.getBoolean("active")) throw PlatformException(PlatformError.INSTITUTION_INACTIVE)
                    }
                }
        }

        private fun validateRelationship(connection: Connection, relationship: AffiliationRelationship) {
            val sql = "select institution_id, type, active from institutions where institution_id in (?, ?)"
            val types = LinkedHashMap<UUID, String>()
            val active = LinkedHashMap<UUID, Boolean>()
            connection.prepareStatement(sql).use { statement ->
                statement.setObject(1, relationship.institutionId())
                statement.setObject(2, relationship.relatedInstitutionId())
                statement.executeQuery().use { resultSet ->
                    while (resultSet.next()) {
                        val id = resultSet.getObject("institution_id", UUID::class.java)
                        types[id] = resultSet.getString("type")
                        active[id] = resultSet.getBoolean("active")
                    }
                }
            }
            if (types.size != 2) throw PlatformException(PlatformError.INSTITUTION_NOT_FOUND)
            if (active[relationship.institutionId()] != true || active[relationship.relatedInstitutionId()] != true) {
                throw PlatformException(PlatformError.INSTITUTION_INACTIVE)
            }
            val sourceType = types[relationship.institutionId()]
            val targetType = types[relationship.relatedInstitutionId()]
            if (relationship.relationshipType() == "AFFILIATED_WITH" &&
                !(sourceType == "COLLEGE" && targetType == "UNIVERSITY")
            ) {
                throw PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID)
            }
            if ((relationship.relationshipType() == "OPERATING_AUTHORITY" ||
                    relationship.relationshipType() == "AWARDING_AUTHORITY") &&
                !(targetType == "UNIVERSITY" || targetType == "COLLEGE")
            ) {
                throw PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID)
            }
        }

        private fun insertCampus(connection: Connection, campus: Campus) {
            connection.prepareStatement(
                "insert into campuses(campus_id, institution_id, name, active, created_at) values (?, ?, ?, ?, now())"
            ).use { statement ->
                statement.setObject(1, campus.campusId())
                statement.setObject(2, campus.institutionId())
                statement.setString(3, campus.name())
                statement.setBoolean(4, campus.active())
                statement.executeUpdate()
            }
        }

        private fun insertDepartment(connection: Connection, department: Department) {
            connection.prepareStatement(
                "insert into departments(department_id, institution_id, campus_id, name, active, created_at) values (?, ?, ?, ?, ?, now())"
            ).use { statement ->
                statement.setObject(1, department.departmentId())
                statement.setObject(2, department.institutionId())
                statement.setObject(3, department.campusId())
                statement.setString(4, department.name())
                statement.setBoolean(5, department.active())
                statement.executeUpdate()
            }
        }

        private fun insertRelationship(connection: Connection, relationship: AffiliationRelationship) {
            connection.prepareStatement(
                "insert into institution_relationships(relationship_id, institution_id, related_institution_id, relationship_type, active, created_at) values (?, ?, ?, ?, ?, now())"
            ).use { statement ->
                statement.setObject(1, relationship.relationshipId())
                statement.setObject(2, relationship.institutionId())
                statement.setObject(3, relationship.relatedInstitutionId())
                statement.setString(4, relationship.relationshipType())
                statement.setBoolean(5, relationship.active())
                statement.executeUpdate()
            }
        }

        private fun insertAudit(
            connection: Connection,
            authentication: Authentication,
            institutionId: UUID?,
            targetId: UUID?,
            action: String,
            outcome: String,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ) {
            connection.prepareStatement(
                """
                insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, target_id, outcome, reason,
                    correlation_id, traceparent, created_at, scope_type, scope_institution_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 'INSTITUTION', ?)
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setString(2, authentication.name)
                statement.setString(3, authentication.attributes["iss"]?.toString())
                statement.setString(4, authentication.name)
                statement.setString(5, action)
                statement.setObject(6, targetId)
                statement.setString(7, outcome)
                statement.setString(8, reason?.substring(0, minOf(500, reason.length)))
                statement.setObject(9, correlationId)
                statement.setString(10, traceparent)
                statement.setObject(11, institutionId)
                statement.executeUpdate()
            }
        }

        private fun claimIdempotency(
            connection: Connection,
            operation: String?,
            institutionId: UUID?,
            key: String,
            intentHash: String
        ): IdempotencyClaim {
            if (operation.isNullOrBlank() || institutionId == null) {
                throw PlatformException(PlatformError.INVALID_REQUEST)
            }
            connection.prepareStatement(
                """
                insert into idempotency_records(operation, scope_type, scope_institution_id, idempotency_key,
                    intent_hash, result_json, created_at)
                values (?, 'INSTITUTION', ?, ?, ?, '{}'::jsonb, now())
                on conflict do nothing
                """.trimIndent()
            ).use { statement ->
                statement.setString(1, operation)
                statement.setObject(2, institutionId)
                statement.setString(3, key)
                statement.setString(4, intentHash)
                if (statement.executeUpdate() == 1) {
                    return IdempotencyClaim(true, null)
                }
            }
            connection.prepareStatement(
                "select intent_hash, result_json::text from idempotency_records where operation = ? " +
                    "and scope_type = 'INSTITUTION' and scope_institution_id = ? and idempotency_key = ?"
            ).use { statement ->
                statement.setString(1, operation)
                statement.setObject(2, institutionId)
                statement.setString(3, key)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) {
                        throw PlatformException(PlatformError.DATABASE_UNAVAILABLE)
                    }
                    if (intentHash != resultSet.getString("intent_hash")) {
                        throw PlatformException(PlatformError.IDEMPOTENCY_CONFLICT)
                    }
                    return IdempotencyClaim(false, resultSet.getString("result_json"))
                }
            }
        }

        private fun completeIdempotency(
            connection: Connection,
            operation: String,
            institutionId: UUID,
            key: String,
            resultJson: String
        ) {
            connection.prepareStatement(
                "update idempotency_records set result_json = cast(? as jsonb) where operation = ? " +
                    "and scope_type = 'INSTITUTION' and scope_institution_id = ? and idempotency_key = ?"
            ).use { statement ->
                statement.setString(1, resultJson)
                statement.setString(2, operation)
                statement.setObject(3, institutionId)
                statement.setString(4, key)
                if (statement.executeUpdate() != 1) {
                    throw PlatformException(PlatformError.DATABASE_UNAVAILABLE)
                }
            }
        }

        private fun campusPage(items: List<Campus>, limit: Int): CampusPage {
            val hasNext = items.size > limit
            val trimmed = if (hasNext) ArrayList(items.subList(0, limit)) else items
            return CampusPage(
                trimmed,
                limit,
                if (hasNext) trimmed[trimmed.size - 1].campusId().toString() else null,
                hasNext
            )
        }

        private fun departmentPage(items: List<Department>, limit: Int): DepartmentPage {
            val hasNext = items.size > limit
            val trimmed = if (hasNext) ArrayList(items.subList(0, limit)) else items
            return DepartmentPage(
                trimmed,
                limit,
                if (hasNext) trimmed[trimmed.size - 1].departmentId().toString() else null,
                hasNext
            )
        }

        private fun relationshipPage(items: List<AffiliationRelationship>, limit: Int): RelationshipPage {
            val hasNext = items.size > limit
            val trimmed = if (hasNext) ArrayList(items.subList(0, limit)) else items
            return RelationshipPage(
                trimmed,
                limit,
                if (hasNext) trimmed[trimmed.size - 1].relationshipId().toString() else null,
                hasNext
            )
        }

        private fun readRelationship(resultSet: ResultSet): AffiliationRelationship = AffiliationRelationship(
            resultSet.getObject("relationship_id", UUID::class.java),
            resultSet.getObject("institution_id", UUID::class.java),
            resultSet.getObject("related_institution_id", UUID::class.java),
            resultSet.getString("relationship_type"),
            resultSet.getBoolean("active")
        )
    }
}
