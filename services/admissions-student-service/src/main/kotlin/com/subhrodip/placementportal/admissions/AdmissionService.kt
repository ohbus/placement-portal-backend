package com.subhrodip.placementportal.admissions

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Value
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource

@Singleton
class AdmissionService(
    private val dataSource: DataSource,
    private val objectMapper: ObjectMapper,
    @Value("\${placementportal.installation-region:IN}") private val installationRegion: String,
) {
    fun createCycle(
        authentication: Authentication?,
        command: AdmissionCycleCommand?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: UUID?,
    ): AdmissionCycle {
        if (command == null || command.institutionId == null || command.name.isNullOrBlank() ||
            command.name.length > 200 || command.opensAt == null || command.closesAt == null ||
            !command.opensAt.isBefore(command.closesAt)
        ) {
            throw AdmissionException(AdmissionError.INVALID_REQUEST)
        }
        val institutionId = command.institutionId
        AdmissionAuthorization.requireOperator(authentication, institutionId, reason)
        requireKey(idempotencyKey)
        val key = idempotencyKey!!
        val cycleId = UUID.randomUUID()
        val cycle = AdmissionCycle(cycleId, institutionId, command.name.trim(), command.opensAt, command.closesAt, "OPEN")
        val result = json(cycle)
        return inTransaction { connection ->
            val prior = claim(connection, "admissions.create-cycle", institutionId, key, fingerprint(command))
            if (prior != null) {
                return@inTransaction read(prior.resultJson, AdmissionCycle::class.java)
            }
            insertCycle(connection, cycle)
            audit(connection, authentication, "admissions.create-cycle", cycleId, institutionId, "SUCCESS", reason, correlationId)
            saveResult(connection, "admissions.create-cycle", institutionId, key, fingerprint(command), result)
            cycle
        }
    }

    @JvmOverloads
    fun submit(
        authentication: Authentication?,
        command: ApplicationCommand?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: UUID?,
        traceparent: String? = null,
    ): AdmissionApplication {
        if (command == null || command.institutionId == null || command.cycleId == null ||
            command.programmeId == null || command.applicantReference == null ||
            !APPLICANT_REF_REGEX.matches(command.applicantReference)
        ) {
            throw AdmissionException(AdmissionError.INVALID_REQUEST)
        }
        validateTraceparent(traceparent)
        val institutionId = command.institutionId
        val cycleId = command.cycleId
        val programmeId = command.programmeId
        val applicantRef = command.applicantReference
        val selfService = isSelfService(authentication)
        if (selfService) {
            AdmissionAuthorization.requireSelfService(authentication, institutionId, applicantRef)
        } else {
            AdmissionAuthorization.requireOperator(authentication, institutionId, reason)
        }
        requireKey(idempotencyKey)
        val key = idempotencyKey!!
        val applicationId = UUID.randomUUID()
        val now = databaseNow()
        val application = AdmissionApplication(applicationId, institutionId, cycleId, programmeId, "SUBMITTED", emptyList(), now, now)
        val result = json(application)
        return inTransaction { connection ->
            val prior = claim(connection, "admissions.submit-application", institutionId, key, fingerprint(command))
            if (prior != null) {
                return@inTransaction read(prior.resultJson, AdmissionApplication::class.java)
            }
            val documentIds = validateDocumentReferences(connection, institutionId, applicantRef, command.documentIds)
            ensureOpenCycle(connection, cycleId, institutionId)
            insertApplication(connection, application, applicantRef)
            audit(connection, authentication, "admissions.submit-application", applicationId, institutionId, "SUCCESS", reason, correlationId)
            linkDocuments(connection, application, documentIds)
            outbox(connection, application, authentication!!, applicantRef, correlationId, causationId(key), traceparent)
            saveResult(connection, "admissions.submit-application", institutionId, key, fingerprint(command), result)
            application
        }
    }

    fun get(authentication: Authentication?, institutionId: UUID?, applicationId: UUID?, reason: String?): AdmissionApplication {
        if (institutionId == null || applicationId == null) {
            throw AdmissionException(AdmissionError.INVALID_REQUEST)
        }
        if (isSelfService(authentication)) {
            AdmissionAuthorization.requireSelfService(authentication, institutionId, applicantReference(applicationId, institutionId))
        } else {
            AdmissionAuthorization.requireOperator(authentication, institutionId, reason)
        }
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select application_id, institution_id, cycle_id, programme_id, state, requested_items::text, created_at, updated_at from applications where application_id = ? and institution_id = ?",
                ).use { statement ->
                    statement.setObject(1, applicationId)
                    statement.setObject(2, institutionId)
                    statement.executeQuery().use { result ->
                        if (!result.next()) {
                            throw AdmissionException(AdmissionError.RESOURCE_HIDDEN)
                        }
                        return readApplication(result)
                    }
                }
            }
        } catch (_: SQLException) {
            throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
        }
    }

    @JvmOverloads
    fun enrol(
        authentication: Authentication?,
        command: EnrolmentCommand?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: UUID?,
        traceparent: String? = null,
    ): Enrolment {
        if (command == null || command.applicationId == null || command.institutionId == null ||
            command.operatingInstitutionId == null || command.awardingInstitutionId == null ||
            command.institutionId != command.operatingInstitutionId ||
            command.institutionId != command.awardingInstitutionId || correlationId == null
        ) {
            throw AdmissionException(AdmissionError.INVALID_REQUEST)
        }
        validateTraceparent(traceparent)
        val applicationId = command.applicationId
        val institutionId = command.institutionId
        val operatingInstitutionId = command.operatingInstitutionId
        val awardingInstitutionId = command.awardingInstitutionId
        AdmissionAuthorization.requireOperator(authentication, institutionId, reason)
        requireKey(idempotencyKey)
        val key = idempotencyKey!!
        val intent = fingerprint(command)
        return inTransaction { connection ->
            val prior = claim(connection, "admissions.enrol", institutionId, key, intent)
            if (prior != null) {
                return@inTransaction read(prior.resultJson, Enrolment::class.java)
            }
            val application = load(connection, applicationId, institutionId)
            if ("ACCEPTED" != application.state) {
                throw AdmissionException(AdmissionError.INVALID_REQUEST)
            }
            val existing = existingEnrolment(connection, applicationId, institutionId)
            if (existing != null) {
                saveResult(connection, "admissions.enrol", institutionId, key, intent, json(existing))
                return@inTransaction existing
            }
            val studentId = UUID.randomUUID()
            val linkageId = UUID.randomUUID()
            val enrolmentId = UUID.randomUUID()
            val now = databaseNow()
            insertStudent(connection, studentId, institutionId, applicationId, now)
            insertLink(connection, linkageId, applicationId, studentId, institutionId, now)
            val enrolment = Enrolment(
                enrolmentId,
                applicationId,
                studentId,
                linkageId,
                institutionId,
                operatingInstitutionId,
                awardingInstitutionId,
                "ENROLLED",
                now,
            )
            insertEnrolment(connection, enrolment, authentication!!.name)
            outboxEnrolled(connection, enrolment, authentication, correlationId, causationId("admissions.enrol", key), traceparent)
            audit(connection, authentication, "admissions.enrol", studentId, institutionId, "SUCCESS", reason, correlationId)
            saveResult(connection, "admissions.enrol", institutionId, key, intent, json(enrolment))
            enrolment
        }
    }

    @JvmOverloads
    fun transition(
        authentication: Authentication?,
        applicationId: UUID?,
        command: ApplicationTransitionCommand?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: UUID?,
        traceparent: String? = null,
    ): AdmissionApplication {
        if (applicationId == null || command == null || command.institutionId == null || command.action.isNullOrBlank()) {
            throw AdmissionException(AdmissionError.INVALID_REQUEST)
        }
        val institutionId = command.institutionId
        val action = command.action
        validateTraceparent(traceparent)
        val decisionReason = reason ?: command.reason
        val selfService = isSelfService(authentication)
        if (selfService) {
            if (action !in setOf("ACCEPT", "WITHDRAW")) {
                throw AdmissionException(AdmissionError.ACCESS_DENIED)
            }
            AdmissionAuthorization.requireSelfService(authentication, institutionId, applicantReference(applicationId, institutionId))
        } else {
            AdmissionAuthorization.requireOperator(authentication, institutionId, decisionReason)
        }
        requireKey(idempotencyKey)
        val key = idempotencyKey!!
        return inTransaction { connection ->
            val intent = fingerprint("$applicationId:$command")
            val prior = claim(connection, "admissions.transition-application", institutionId, key, intent)
            if (prior != null) {
                return@inTransaction read(prior.resultJson, AdmissionApplication::class.java)
            }
            val current = load(connection, applicationId, institutionId)
            val next = nextState(current.state, action)
            if (("START_REVIEW" == action || "VERIFY" == action) && decisionReason.isNullOrBlank()) {
                throw AdmissionException(AdmissionError.INVALID_REQUEST)
            }
            if ("VERIFY" == action && !command.requestedItems.isNullOrEmpty()) {
                throw AdmissionException(AdmissionError.INVALID_REQUEST)
            }
            if ("OFFER" == action) {
                ensureVerified(connection, applicationId, institutionId)
            }
            val requestedItems = command.requestedItems?.toList() ?: emptyList()
            if ("REQUEST_INFORMATION" == action && requestedItems.isEmpty()) {
                throw AdmissionException(AdmissionError.INVALID_REQUEST)
            }
            val now = databaseNow()
            val updated = AdmissionApplication(
                current.applicationId,
                current.institutionId,
                current.cycleId,
                current.programmeId,
                next,
                requestedItems,
                current.createdAt,
                now,
            )
            connection.prepareStatement(
                "update applications set state = ?, requested_items = cast(? as jsonb), updated_at = ? where application_id = ? and institution_id = ? and state = ?",
            ).use { update ->
                update.setString(1, next)
                update.setString(2, json(requestedItems))
                update.setTimestamp(3, Timestamp.from(now))
                update.setObject(4, applicationId)
                update.setObject(5, institutionId)
                update.setString(6, current.state)
                if (update.executeUpdate() != 1) {
                    throw AdmissionException(AdmissionError.IDEMPOTENCY_CONFLICT)
                }
            }
            connection.prepareStatement(
                "insert into application_transitions(transition_id, application_id, from_state, to_state, action, actor_subject, reason, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
            ).use { insert ->
                insert.setObject(1, UUID.randomUUID())
                insert.setObject(2, applicationId)
                insert.setString(3, current.state)
                insert.setString(4, next)
                insert.setString(5, action)
                insert.setString(6, authentication!!.name)
                insert.setString(7, decisionReason)
                insert.setTimestamp(8, Timestamp.from(now))
                insert.executeUpdate()
            }
            if ("START_REVIEW" == action || "VERIFY" == action) {
                recordVerification(connection, applicationId, institutionId, authentication!!, decisionReason, now)
            }
            audit(connection, authentication, "admissions.transition-application", applicationId, institutionId, "SUCCESS", decisionReason, correlationId, traceparent)
            saveResult(connection, "admissions.transition-application", institutionId, key, intent, json(updated))
            updated
        }
    }

    private fun load(connection: Connection, applicationId: UUID, institutionId: UUID): AdmissionApplication {
        connection.prepareStatement(
            "select application_id, institution_id, cycle_id, programme_id, state, requested_items::text, created_at, updated_at from applications where application_id = ? and institution_id = ? for update",
        ).use { statement ->
            statement.setObject(1, applicationId)
            statement.setObject(2, institutionId)
            statement.executeQuery().use { result ->
                if (!result.next()) {
                    throw AdmissionException(AdmissionError.RESOURCE_HIDDEN)
                }
                return readApplication(result)
            }
        }
    }

    private fun existingEnrolment(connection: Connection, applicationId: UUID, institutionId: UUID): Enrolment? {
        connection.prepareStatement(
            "select enrolment_id, application_id, student_id, linkage_id, institution_id, " +
                "operating_institution_id, awarding_institution_id, status, enrolled_at " +
                "from enrolments where application_id = ? and institution_id = ?",
        ).use { statement ->
            statement.setObject(1, applicationId)
            statement.setObject(2, institutionId)
            statement.executeQuery().use { result ->
                return if (!result.next()) null else readEnrolment(result)
            }
        }
    }

    private fun readEnrolment(result: ResultSet): Enrolment = Enrolment(
        result.getObject(1, UUID::class.java),
        result.getObject(2, UUID::class.java),
        result.getObject(3, UUID::class.java),
        result.getObject(4, UUID::class.java),
        result.getObject(5, UUID::class.java),
        result.getObject(6, UUID::class.java),
        result.getObject(7, UUID::class.java),
        result.getString(8),
        result.getTimestamp(9).toInstant(),
    )

    private fun applicantReference(applicationId: UUID, institutionId: UUID): String {
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement("select applicant_reference from applications where application_id = ? and institution_id = ?").use { statement ->
                    statement.setObject(1, applicationId)
                    statement.setObject(2, institutionId)
                    statement.executeQuery().use { result ->
                        if (!result.next()) {
                            throw AdmissionException(AdmissionError.RESOURCE_HIDDEN)
                        }
                        return result.getString(1)
                    }
                }
            }
        } catch (_: SQLException) {
            throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
        }
    }

    private fun ensureOpenCycle(connection: Connection, cycleId: UUID, institutionId: UUID) {
        connection.prepareStatement("select status, opens_at, closes_at from admission_cycles where cycle_id = ? and institution_id = ?").use { statement ->
            statement.setObject(1, cycleId)
            statement.setObject(2, institutionId)
            statement.executeQuery().use { result ->
                if (!result.next() || "OPEN" != result.getString("status")) {
                    throw AdmissionException(AdmissionError.RESOURCE_HIDDEN)
                }
                val now = Instant.now()
                if (now.isBefore(result.getTimestamp("opens_at").toInstant()) || now.isAfter(result.getTimestamp("closes_at").toInstant())) {
                    throw AdmissionException(AdmissionError.INVALID_REQUEST)
                }
            }
        }
    }

    private fun insertCycle(connection: Connection, cycle: AdmissionCycle) {
        connection.prepareStatement(
            "insert into admission_cycles(cycle_id, institution_id, name, opens_at, closes_at, status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, cycle.cycleId)
            statement.setObject(2, cycle.institutionId)
            statement.setString(3, cycle.name)
            statement.setTimestamp(4, Timestamp.from(cycle.opensAt))
            statement.setTimestamp(5, Timestamp.from(cycle.closesAt))
            statement.setString(6, cycle.status)
            val now = databaseNow()
            statement.setTimestamp(7, Timestamp.from(now))
            statement.setTimestamp(8, Timestamp.from(now))
            statement.executeUpdate()
        }
    }

    private fun insertApplication(connection: Connection, application: AdmissionApplication, applicantReference: String) {
        connection.prepareStatement(
            "insert into applications(application_id, institution_id, cycle_id, programme_id, applicant_reference, state, requested_items, created_at, updated_at) values (?, ?, ?, ?, ?, ?, '[]'::jsonb, ?, ?)",
        ).use { statement ->
            statement.setObject(1, application.applicationId)
            statement.setObject(2, application.institutionId)
            statement.setObject(3, application.cycleId)
            statement.setObject(4, application.programmeId)
            statement.setString(5, applicantReference)
            statement.setString(6, application.state)
            statement.setTimestamp(7, Timestamp.from(application.createdAt))
            statement.setTimestamp(8, Timestamp.from(application.updatedAt))
            statement.executeUpdate()
        }
    }

    private fun outbox(
        connection: Connection,
        application: AdmissionApplication,
        authentication: Authentication,
        dataSubjectRef: String,
        correlationId: UUID?,
        causationId: UUID,
        traceparent: String?,
    ) {
        val eventId = UUID.randomUUID()
        val event = linkedMapOf<String, Any?>(
            "specversion" to "1.0",
            "id" to eventId,
            "type" to "student.application.submitted",
            "source" to "admissions-student-service",
            "time" to databaseNow(),
            "subject" to "application/${application.applicationId}",
            "schemaVersion" to "v1",
            "aggregateId" to application.applicationId,
            "institutionId" to application.institutionId,
            "actorId" to authentication.name,
            "correlationId" to correlationId,
            "causationId" to causationId,
            "datacontenttype" to "application/json",
        )
        if (!traceparent.isNullOrBlank()) {
            event["traceparent"] = traceparent
        }
        event["dataschema"] = "https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json"
        event["privacy"] = privacyEnvelope(application, dataSubjectRef)
        event["data"] = mapOf(
            "applicationId" to application.applicationId,
            "institutionId" to application.institutionId,
            "cycleId" to application.cycleId,
            "programmeId" to application.programmeId,
        )
        validateApplicationSubmittedEvent(event)
        val payload = json(event)
        connection.prepareStatement(
            "insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, correlation_id, traceparent) values (?, ?, ?, cast(? as jsonb), 0, ?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, eventId)
            statement.setString(2, "student.application.v1")
            statement.setString(3, application.applicationId.toString())
            statement.setString(4, payload)
            statement.setTimestamp(5, Timestamp.from(databaseNow()))
            statement.setObject(6, correlationId)
            statement.setString(7, traceparent)
            statement.executeUpdate()
        }
    }

    private fun outboxEnrolled(
        connection: Connection,
        enrolment: Enrolment,
        authentication: Authentication,
        correlationId: UUID,
        causationId: UUID,
        traceparent: String?,
    ) {
        val eventId = UUID.randomUUID()
        val event = linkedMapOf<String, Any?>(
            "specversion" to "1.0",
            "id" to eventId,
            "type" to "student.enrolled",
            "source" to "admissions-student-service",
            "time" to enrolment.enrolledAt,
            "subject" to "student/${enrolment.studentId}",
            "schemaVersion" to "v1",
            "aggregateId" to enrolment.studentId,
            "institutionId" to enrolment.institutionId,
            "actorId" to authentication.name,
            "correlationId" to correlationId,
            "causationId" to causationId,
            "datacontenttype" to "application/json",
        )
        if (!traceparent.isNullOrBlank()) {
            event["traceparent"] = traceparent
        }
        event["dataschema"] = "https://contracts.placementportal.local/json-schema/v1/student-enrolled-event.schema.json"
        event["privacy"] = enrolledPrivacy(enrolment)
        event["data"] = mapOf(
            "studentId" to enrolment.studentId,
            "institutionId" to enrolment.institutionId,
            "applicationId" to enrolment.applicationId,
            "enrolmentId" to enrolment.enrolmentId,
            "linkageId" to enrolment.linkageId,
            "operatingInstitutionId" to enrolment.operatingInstitutionId,
            "awardingInstitutionId" to enrolment.awardingInstitutionId,
        )
        validateStudentEnrolledEvent(event)
        connection.prepareStatement(
            "insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, correlation_id, traceparent) " +
                "values (?, ?, ?, cast(? as jsonb), 0, ?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, eventId)
            statement.setString(2, "student.enrolled.v1")
            statement.setString(3, enrolment.studentId.toString())
            statement.setString(4, json(event))
            statement.setTimestamp(5, Timestamp.from(enrolment.enrolledAt))
            statement.setObject(6, correlationId)
            statement.setString(7, traceparent)
            statement.executeUpdate()
        }
    }

    private fun enrolledPrivacy(enrolment: Enrolment): Map<String, Any> = linkedMapOf(
        "purpose" to "academic-administration",
        "jurisdiction" to "IN_DPDP",
        "legalBasis" to "requested-service",
        "noticeVersion" to "v1",
        "retentionClass" to "academic-statutory",
        "institutionId" to enrolment.institutionId,
        "installationRegion" to installationRegion,
        "dataSubjectRef" to "student:${enrolment.studentId}",
        "processingRestriction" to "NONE",
    )

    private fun privacyEnvelope(application: AdmissionApplication, dataSubjectRef: String): Map<String, Any> = linkedMapOf(
        "purpose" to "admissions",
        "jurisdiction" to "IN_DPDP",
        "legalBasis" to "requested-service",
        "noticeVersion" to "v1",
        "retentionClass" to "admissions-active",
        "institutionId" to application.institutionId,
        "installationRegion" to installationRegion,
        "dataSubjectRef" to dataSubjectRef,
        "processingRestriction" to "NONE",
    )

    private fun validateDocumentReferences(
        connection: Connection,
        institutionId: UUID,
        applicantRef: String,
        rawDocumentIds: List<UUID?>?,
    ): List<UUID> {
        if (rawDocumentIds.isNullOrEmpty()) {
            return emptyList()
        }
        if (rawDocumentIds.size > 50 || rawDocumentIds.size != rawDocumentIds.toSet().size || rawDocumentIds.any { it == null }) {
            throw AdmissionException(AdmissionError.INVALID_REQUEST)
        }
        val documentIds = rawDocumentIds.filterNotNull()
        connection.prepareStatement(
            "select applicant_reference, applicant_reference_hash, scan_status, expires_at " +
                "from document_references where document_id = ? and institution_id = ? for share",
        ).use { statement ->
            for (documentId in documentIds) {
                statement.setObject(1, documentId)
                statement.setObject(2, institutionId)
                statement.executeQuery().use { result ->
                    if (!result.next()) {
                        throw AdmissionException(AdmissionError.ACCESS_DENIED)
                    }
                    val applicantReference = result.getString("applicant_reference")
                    val applicantHash = result.getString("applicant_reference_hash")
                    val applicantMatches = applicantRef == applicantReference ||
                        (applicantHash != null && fingerprint(applicantRef) == applicantHash)
                    if (!applicantMatches ||
                        "CLEAN" != result.getString("scan_status") ||
                        !result.getTimestamp("expires_at").toInstant().isAfter(Instant.now())
                    ) {
                        throw AdmissionException(AdmissionError.ACCESS_DENIED)
                    }
                }
            }
        }
        return documentIds
    }

    private fun linkDocuments(connection: Connection, application: AdmissionApplication, documentIds: List<UUID>) {
        if (documentIds.isEmpty()) {
            return
        }
        connection.prepareStatement("insert into application_documents(application_id, document_id, institution_id, linked_at) values (?, ?, ?, ?)").use { statement ->
            for (documentId in documentIds) {
                statement.setObject(1, application.applicationId)
                statement.setObject(2, documentId)
                statement.setObject(3, application.institutionId)
                statement.setTimestamp(4, Timestamp.from(databaseNow()))
                statement.addBatch()
            }
            statement.executeBatch()
        }
    }

    private fun audit(
        connection: Connection,
        authentication: Authentication?,
        action: String,
        target: UUID,
        institutionId: UUID,
        outcome: String,
        reason: String?,
        correlationId: UUID?,
        traceparent: String? = null,
    ) {
        connection.prepareStatement(
            "insert into audit_records(audit_id, actor_subject, action, target_id, institution_id, outcome, reason, correlation_id, traceparent, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setString(2, authentication?.name ?: "unknown")
            statement.setString(3, action)
            statement.setObject(4, target)
            statement.setObject(5, institutionId)
            statement.setString(6, outcome)
            statement.setString(7, reason)
            statement.setObject(8, correlationId ?: UUID.randomUUID())
            statement.setString(9, traceparent)
            statement.setTimestamp(10, Timestamp.from(databaseNow()))
            statement.executeUpdate()
        }
    }

    private fun claim(connection: Connection, operation: String, institutionId: UUID, key: String, intent: String): Idempotent? {
        connection.prepareStatement(
            "insert into idempotency_records(operation, institution_id, idempotency_key, intent_hash, result_json, created_at) values (?, ?, ?, ?, '{}'::jsonb, ?) on conflict (operation, institution_id, idempotency_key) do nothing",
        ).use { insert ->
            insert.setString(1, operation)
            insert.setObject(2, institutionId)
            insert.setString(3, key)
            insert.setString(4, intent)
            insert.setTimestamp(5, Timestamp.from(databaseNow()))
            if (insert.executeUpdate() == 1) {
                return null
            }
        }
        connection.prepareStatement(
            "select intent_hash, result_json::text from idempotency_records where operation = ? and institution_id = ? and idempotency_key = ?",
        ).use { select ->
            select.setString(1, operation)
            select.setObject(2, institutionId)
            select.setString(3, key)
            select.executeQuery().use { result ->
                if (!result.next()) {
                    throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
                }
                if (intent != result.getString("intent_hash")) {
                    throw AdmissionException(AdmissionError.IDEMPOTENCY_CONFLICT)
                }
                val json = result.getString("result_json")
                if ("{}" == json) {
                    throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
                }
                return Idempotent(result.getString("intent_hash"), json)
            }
        }
    }

    private fun readApplication(result: ResultSet): AdmissionApplication {
        try {
            val items = objectMapper.readValue(result.getString(6), STRING_LIST)
            return AdmissionApplication(
                result.getObject(1, UUID::class.java),
                result.getObject(2, UUID::class.java),
                result.getObject(3, UUID::class.java),
                result.getObject(4, UUID::class.java),
                result.getString(5),
                items,
                result.getTimestamp(7).toInstant(),
                result.getTimestamp(8).toInstant(),
            )
        } catch (_: JsonProcessingException) {
            throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
        }
    }

    private fun json(value: Any): String = try {
        objectMapper.writeValueAsString(value)
    } catch (_: JsonProcessingException) {
        throw AdmissionException(AdmissionError.UNEXPECTED)
    }

    private fun <T> read(value: String, type: Class<T>): T = try {
        objectMapper.readValue(value, type)
    } catch (_: JsonProcessingException) {
        throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
    }

    private fun <T> inTransaction(work: (Connection) -> T): T {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val result = work(connection)
                    connection.commit()
                    return result
                } catch (e: RuntimeException) {
                    connection.rollback()
                    throw e
                } catch (_: SQLException) {
                    connection.rollback()
                    throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
                }
            }
        } catch (_: SQLException) {
            throw AdmissionException(AdmissionError.DATABASE_UNAVAILABLE)
        }
    }

    private data class Idempotent(val intentHash: String, val resultJson: String)

    companion object {
        private val STRING_LIST = object : TypeReference<List<String>>() {}
        private val APPLICANT_REF_REGEX = Regex("[A-Za-z0-9._:-]{1,128}")
        private val TRACEPARENT_REGEX = Regex("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")
        private val STUDENT_SUBJECT_REGEX = Regex("^student/[0-9a-f-]{36}$")
        private val REQUIRED_EVENT_KEYS = listOf(
            "specversion", "id", "type", "source", "time", "subject",
            "schemaVersion", "aggregateId", "institutionId", "actorId", "correlationId", "causationId",
            "datacontenttype", "dataschema", "privacy", "data",
        )
        private val PRIVACY_KEYS = setOf(
            "purpose", "jurisdiction", "legalBasis", "noticeVersion", "retentionClass",
            "institutionId", "installationRegion", "dataSubjectRef", "processingRestriction",
        )

        @JvmStatic
        fun nextState(current: String, action: String): String = when (action) {
            "START_REVIEW" -> require(current, "SUBMITTED", "UNDER_REVIEW")
            "VERIFY" -> require(current, "UNDER_REVIEW", "UNDER_REVIEW")
            "REQUEST_INFORMATION" -> require(current, "UNDER_REVIEW", "NEEDS_INFORMATION")
            "RESUBMIT" -> require(current, "NEEDS_INFORMATION", "UNDER_REVIEW")
            "WAITLIST" -> require(current, "UNDER_REVIEW", "WAITLISTED")
            "OFFER" -> {
                if ("UNDER_REVIEW" != current && "WAITLISTED" != current) {
                    throw AdmissionException(AdmissionError.INVALID_REQUEST)
                }
                "OFFERED"
            }
            "REJECT" -> {
                if (current !in setOf("UNDER_REVIEW", "WAITLISTED")) {
                    throw AdmissionException(AdmissionError.INVALID_REQUEST)
                }
                "REJECTED"
            }
            "ACCEPT" -> require(current, "OFFERED", "ACCEPTED")
            "WITHDRAW" -> {
                if (current in setOf("REJECTED", "WITHDRAWN")) {
                    throw AdmissionException(AdmissionError.INVALID_REQUEST)
                }
                "WITHDRAWN"
            }
            else -> throw AdmissionException(AdmissionError.INVALID_REQUEST)
        }

        @JvmStatic
        fun validateApplicationSubmittedEvent(event: Map<String, Any?>) {
            val actor = event["actorId"] as? String
            val schema = event["dataschema"] as? String
            val subject = event["subject"] as? String
            val privacy = event["privacy"] as? Map<*, *>
            val data = event["data"] as? Map<*, *>
            val institutionId = event["institutionId"] as? UUID
            val aggregateId = event["aggregateId"] as? UUID
            if (!event.keys.containsAll(REQUIRED_EVENT_KEYS) ||
                !event.keys.all { it in REQUIRED_EVENT_KEYS || it == "traceparent" } ||
                "1.0" != event["specversion"] ||
                "student.application.submitted" != event["type"] ||
                "admissions-student-service" != event["source"] ||
                event["id"] !is UUID ||
                event["time"] !is Instant ||
                aggregateId == null ||
                institutionId == null ||
                actor.isNullOrBlank() ||
                event["correlationId"] !is UUID ||
                event["causationId"] !is UUID ||
                "v1" != event["schemaVersion"] ||
                "application/json" != event["datacontenttype"] ||
                "https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json" != schema ||
                subject == null || !subject.startsWith("application/") ||
                privacy == null || !privacy.keys.containsAll(PRIVACY_KEYS) ||
                !privacyMatchesInstitution(privacy, institutionId) ||
                data == null || data.keys != setOf("applicationId", "institutionId", "cycleId", "programmeId") ||
                !subjectMatchesAggregate(subject, aggregateId) ||
                !uuidDataMatchesApplication(data, aggregateId, institutionId)
            ) {
                throw AdmissionException(AdmissionError.UNEXPECTED)
            }
            if (event.containsKey("traceparent")) {
                val traceparent = event["traceparent"] as? String
                if (traceparent == null || !TRACEPARENT_REGEX.matches(traceparent)) {
                    throw AdmissionException(AdmissionError.UNEXPECTED)
                }
            }
        }

        @JvmStatic
        fun validateStudentEnrolledEvent(event: Map<String, Any?>) {
            val actor = event["actorId"] as? String
            val subject = event["subject"] as? String
            val privacy = event["privacy"] as? Map<*, *>
            val data = event["data"] as? Map<*, *>
            if (!event.keys.containsAll(REQUIRED_EVENT_KEYS) ||
                !event.keys.all { it in REQUIRED_EVENT_KEYS || it == "traceparent" } ||
                "1.0" != event["specversion"] ||
                "student.enrolled" != event["type"] ||
                "admissions-student-service" != event["source"] ||
                event["id"] !is UUID ||
                event["time"] !is Instant ||
                event["aggregateId"] !is UUID ||
                event["institutionId"] !is UUID ||
                actor.isNullOrBlank() ||
                event["correlationId"] !is UUID ||
                event["causationId"] !is UUID ||
                "v1" != event["schemaVersion"] ||
                "application/json" != event["datacontenttype"] ||
                "https://contracts.placementportal.local/json-schema/v1/student-enrolled-event.schema.json" != event["dataschema"] ||
                subject == null || !STUDENT_SUBJECT_REGEX.matches(subject) ||
                privacy == null || !privacy.keys.containsAll(PRIVACY_KEYS) ||
                data == null || data.keys != setOf("studentId", "institutionId", "applicationId", "enrolmentId", "linkageId", "operatingInstitutionId", "awardingInstitutionId") ||
                data.values.any { it !is UUID }
            ) {
                throw AdmissionException(AdmissionError.UNEXPECTED)
            }
            if (event.containsKey("traceparent")) {
                val traceparent = event["traceparent"] as? String
                if (traceparent == null || !TRACEPARENT_REGEX.matches(traceparent)) {
                    throw AdmissionException(AdmissionError.UNEXPECTED)
                }
            }
        }

        private fun insertStudent(connection: Connection, studentId: UUID, institutionId: UUID, applicationId: UUID, now: Instant) {
            connection.prepareStatement(
                "insert into students(student_id, institution_id, source_application_id, created_at, updated_at) values (?, ?, ?, ?, ?)",
            ).use { statement ->
                statement.setObject(1, studentId)
                statement.setObject(2, institutionId)
                statement.setObject(3, applicationId)
                statement.setTimestamp(4, Timestamp.from(now))
                statement.setTimestamp(5, Timestamp.from(now))
                statement.executeUpdate()
            }
        }

        private fun insertLink(connection: Connection, linkageId: UUID, applicationId: UUID, studentId: UUID, institutionId: UUID, now: Instant) {
            connection.prepareStatement(
                "insert into application_student_links(linkage_id, application_id, student_id, institution_id, linked_at) values (?, ?, ?, ?, ?)",
            ).use { statement ->
                statement.setObject(1, linkageId)
                statement.setObject(2, applicationId)
                statement.setObject(3, studentId)
                statement.setObject(4, institutionId)
                statement.setTimestamp(5, Timestamp.from(now))
                statement.executeUpdate()
            }
        }

        private fun insertEnrolment(connection: Connection, enrolment: Enrolment, actorSubject: String) {
            connection.prepareStatement(
                "insert into enrolments(enrolment_id, application_id, student_id, linkage_id, institution_id, " +
                    "operating_institution_id, awarding_institution_id, status, actor_subject, enrolled_at) " +
                    "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).use { statement ->
                statement.setObject(1, enrolment.enrolmentId)
                statement.setObject(2, enrolment.applicationId)
                statement.setObject(3, enrolment.studentId)
                statement.setObject(4, enrolment.linkageId)
                statement.setObject(5, enrolment.institutionId)
                statement.setObject(6, enrolment.operatingInstitutionId)
                statement.setObject(7, enrolment.awardingInstitutionId)
                statement.setString(8, enrolment.status)
                statement.setString(9, actorSubject)
                statement.setTimestamp(10, Timestamp.from(enrolment.enrolledAt))
                statement.executeUpdate()
            }
        }

        private fun isSelfService(authentication: Authentication?): Boolean =
            authentication != null &&
                authentication.roles.any { it == "applicant" || it == "student" } &&
                authentication.roles.none { it == "institution-operator" || it == "platform-super-admin" }

        private fun ensureVerified(connection: Connection, applicationId: UUID, institutionId: UUID) {
            connection.prepareStatement(
                "select 1 from application_verification_decisions where application_id = ? and institution_id = ? and decision = 'VERIFIED' limit 1",
            ).use { statement ->
                statement.setObject(1, applicationId)
                statement.setObject(2, institutionId)
                statement.executeQuery().use { result ->
                    if (!result.next()) {
                        throw AdmissionException(AdmissionError.INVALID_REQUEST)
                    }
                }
            }
        }

        private fun recordVerification(
            connection: Connection,
            applicationId: UUID,
            institutionId: UUID,
            authentication: Authentication,
            reason: String?,
            now: Instant,
        ) {
            connection.prepareStatement(
                "insert into application_verification_decisions(decision_id, application_id, institution_id, decision, result, actor_subject, reason, created_at) values (?, ?, ?, 'VERIFIED', 'COMPLETE', ?, ?, ?)",
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setObject(2, applicationId)
                statement.setObject(3, institutionId)
                statement.setString(4, authentication.name)
                statement.setString(5, reason)
                statement.setTimestamp(6, Timestamp.from(now))
                statement.executeUpdate()
            }
        }

        private fun require(current: String, expected: String, next: String): String {
            if (expected != current) {
                throw AdmissionException(AdmissionError.INVALID_REQUEST)
            }
            return next
        }

        private fun databaseNow(): Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

        private fun subjectMatchesAggregate(subject: String, aggregateId: UUID): Boolean =
            subject == "application/$aggregateId"

        private fun uuidDataMatchesApplication(data: Map<*, *>, applicationId: UUID, institutionId: UUID): Boolean =
            data.values.all { it is UUID } &&
                applicationId == data["applicationId"] &&
                institutionId == data["institutionId"]

        private fun privacyMatchesInstitution(privacy: Map<*, *>, institutionId: UUID): Boolean =
            privacy.keys.all { it is String } &&
                privacy.keys == PRIVACY_KEYS &&
                privacy.values.all { it is String || it is UUID } &&
                institutionId == privacy["institutionId"] &&
                privacy["jurisdiction"] in setOf("IN_DPDP", "EU_GDPR", "IN_AND_EU") &&
                privacy["installationRegion"] in setOf("IN", "EU") &&
                privacy["processingRestriction"] in setOf("NONE", "RESTRICTED", "OBJECTED")

        private fun causationId(idempotencyKey: String): UUID =
            causationId("admissions.submit-application", idempotencyKey)

        private fun causationId(operation: String, idempotencyKey: String): UUID =
            UUID.nameUUIDFromBytes("$operation:$idempotencyKey".toByteArray(StandardCharsets.UTF_8))

        private fun validateTraceparent(traceparent: String?) {
            if (!traceparent.isNullOrBlank() && !TRACEPARENT_REGEX.matches(traceparent)) {
                throw AdmissionException(AdmissionError.INVALID_REQUEST)
            }
        }

        private fun saveResult(connection: Connection, operation: String, institutionId: UUID, key: String, intent: String, result: String) {
            connection.prepareStatement(
                "update idempotency_records set result_json = cast(? as jsonb) where operation = ? and institution_id = ? and idempotency_key = ? and intent_hash = ?",
            ).use { update ->
                update.setString(1, result)
                update.setString(2, operation)
                update.setObject(3, institutionId)
                update.setString(4, key)
                update.setString(5, intent)
                update.executeUpdate()
            }
        }

        private fun requireKey(key: String?) {
            if (key == null || key.length < 8 || key.length > 128) {
                throw AdmissionException(AdmissionError.IDEMPOTENCY_KEY_INVALID)
            }
        }

        private fun fingerprint(value: Any): String = try {
            hex(MessageDigest.getInstance("SHA-256").digest(value.toString().toByteArray(StandardCharsets.UTF_8)))
        } catch (_: NoSuchAlgorithmException) {
            throw AdmissionException(AdmissionError.UNEXPECTED)
        }

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}
