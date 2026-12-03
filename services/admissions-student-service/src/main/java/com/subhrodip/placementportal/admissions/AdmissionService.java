package com.subhrodip.placementportal.admissions;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.annotation.Value;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.UUID;

@Singleton
public final class AdmissionService {
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };
    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final String installationRegion;

    public AdmissionService(DataSource dataSource, ObjectMapper objectMapper,
                            @Value("${placementportal.installation-region:IN}") String installationRegion) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.installationRegion = installationRegion;
    }

    public AdmissionCycle createCycle(Authentication authentication, AdmissionCycleCommand command,
                                       String idempotencyKey, String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.name() == null
                || command.name().isBlank() || command.name().length() > 200
                || command.opensAt() == null || command.closesAt() == null
                || !command.opensAt().isBefore(command.closesAt())) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
        AdmissionAuthorization.requireOperator(authentication, command.institutionId(), reason);
        requireKey(idempotencyKey);
        UUID cycleId = UUID.randomUUID();
        AdmissionCycle cycle = new AdmissionCycle(cycleId, command.institutionId(), command.name().trim(),
                command.opensAt(), command.closesAt(), "OPEN");
        String result = json(cycle);
        return inTransaction(connection -> {
            Idempotent prior = claim(connection, "admissions.create-cycle", command.institutionId(),
                    idempotencyKey, fingerprint(command));
            if (prior != null) {
                return read(prior.resultJson(), AdmissionCycle.class);
            }
            insertCycle(connection, cycle);
            audit(connection, authentication, "admissions.create-cycle", cycleId, command.institutionId(),
                    "SUCCESS", reason, correlationId);
            saveResult(connection, "admissions.create-cycle", command.institutionId(), idempotencyKey,
                    fingerprint(command), result);
            return cycle;
        });
    }

    public AdmissionApplication submit(Authentication authentication, ApplicationCommand command,
                                       String idempotencyKey, String reason, UUID correlationId,
                                       String traceparent) {
        if (command == null || command.institutionId() == null || command.cycleId() == null
                || command.programmeId() == null || command.applicantReference() == null
                || !command.applicantReference().matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
        boolean selfService = authentication != null
                && authentication.getRoles().stream().anyMatch(role -> role.equals("applicant") || role.equals("student"))
                && authentication.getRoles().stream().noneMatch(role ->
                role.equals("institution-operator") || role.equals("platform-super-admin"));
        if (selfService) {
            AdmissionAuthorization.requireSelfService(authentication, command.institutionId(), command.applicantReference());
        } else {
            AdmissionAuthorization.requireOperator(authentication, command.institutionId(), reason);
        }
        requireKey(idempotencyKey);
        UUID applicationId = UUID.randomUUID();
        Instant now = databaseNow();
        AdmissionApplication application = new AdmissionApplication(applicationId, command.institutionId(),
                command.cycleId(), command.programmeId(), "SUBMITTED", List.of(), now, now);
        String result = json(application);
        return inTransaction(connection -> {
            Idempotent prior = claim(connection, "admissions.submit-application", command.institutionId(),
                    idempotencyKey, fingerprint(command));
            if (prior != null) {
                return read(prior.resultJson(), AdmissionApplication.class);
            }
            validateDocumentReferences(connection, command);
            ensureOpenCycle(connection, command.cycleId(), command.institutionId());
            insertApplication(connection, application, command.applicantReference());
            audit(connection, authentication, "admissions.submit-application", applicationId,
                    command.institutionId(), "SUCCESS", reason, correlationId);
            linkDocuments(connection, application, command.documentIds());
            outbox(connection, application, authentication, command.applicantReference(), correlationId,
                    causationId(idempotencyKey), traceparent);
            saveResult(connection, "admissions.submit-application", command.institutionId(), idempotencyKey,
                    fingerprint(command), result);
            return application;
        });
    }

    public AdmissionApplication get(Authentication authentication, UUID institutionId, UUID applicationId,
                                     String reason) {
        if (institutionId == null || applicationId == null) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
        if (isSelfService(authentication)) {
            AdmissionAuthorization.requireSelfService(authentication, institutionId,
                    applicantReference(applicationId, institutionId));
        } else {
            AdmissionAuthorization.requireOperator(authentication, institutionId, reason);
        }
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select application_id, institution_id, cycle_id, programme_id, state, requested_items::text, created_at, updated_at from applications where application_id = ? and institution_id = ?")) {
            statement.setObject(1, applicationId);
            statement.setObject(2, institutionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new AdmissionException(AdmissionError.RESOURCE_HIDDEN);
                }
                return readApplication(result);
            }
        } catch (SQLException e) {
            throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
        }
    }

    public Enrolment enrol(Authentication authentication, EnrolmentCommand command, String idempotencyKey,
                           String reason, UUID correlationId) {
        return enrol(authentication, command, idempotencyKey, reason, correlationId, null);
    }

    public Enrolment enrol(Authentication authentication, EnrolmentCommand command, String idempotencyKey,
                           String reason, UUID correlationId, String traceparent) {
        if (command == null || command.applicationId() == null || command.institutionId() == null
                || command.operatingInstitutionId() == null || command.awardingInstitutionId() == null
                || !command.institutionId().equals(command.operatingInstitutionId())
                || !command.institutionId().equals(command.awardingInstitutionId())
                || correlationId == null) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
        AdmissionAuthorization.requireOperator(authentication, command.institutionId(), reason);
        requireKey(idempotencyKey);
        String intent = fingerprint(command);
        return inTransaction(connection -> {
            Idempotent prior = claim(connection, "admissions.enrol", command.institutionId(), idempotencyKey, intent);
            if (prior != null) {
                return read(prior.resultJson(), Enrolment.class);
            }
            AdmissionApplication application = load(connection, command.applicationId(), command.institutionId());
            if (!"ACCEPTED".equals(application.state())) {
                throw new AdmissionException(AdmissionError.INVALID_REQUEST);
            }
            Enrolment existing = existingEnrolment(connection, command.applicationId(), command.institutionId());
            if (existing != null) {
                String existingJson = json(existing);
                saveResult(connection, "admissions.enrol", command.institutionId(), idempotencyKey, intent,
                        existingJson);
                return existing;
            }
            UUID studentId = UUID.randomUUID();
            UUID linkageId = UUID.randomUUID();
            UUID enrolmentId = UUID.randomUUID();
            Instant now = databaseNow();
            insertStudent(connection, studentId, command.institutionId(), command.applicationId(), now);
            insertLink(connection, linkageId, command.applicationId(), studentId, command.institutionId(), now);
            Enrolment enrolment = new Enrolment(enrolmentId, command.applicationId(), studentId, linkageId,
                    command.institutionId(), command.operatingInstitutionId(), command.awardingInstitutionId(),
                    "ENROLLED", now);
            insertEnrolment(connection, enrolment, authentication.getName());
            outboxEnrolled(connection, enrolment, authentication, correlationId,
                    causationId("admissions.enrol", idempotencyKey), traceparent);
            audit(connection, authentication, "admissions.enrol", studentId, command.institutionId(),
                    "SUCCESS", reason, correlationId);
            saveResult(connection, "admissions.enrol", command.institutionId(), idempotencyKey, intent,
                    json(enrolment));
            return enrolment;
        });
    }

    public AdmissionApplication transition(Authentication authentication, UUID applicationId,
                                           ApplicationTransitionCommand command, String idempotencyKey,
                                           String reason, UUID correlationId) {
        return transition(authentication, applicationId, command, idempotencyKey, reason, correlationId, null);
    }

    public AdmissionApplication transition(Authentication authentication, UUID applicationId,
                                           ApplicationTransitionCommand command, String idempotencyKey,
                                           String reason, UUID correlationId, String traceparent) {
        if (applicationId == null || command == null || command.institutionId() == null
                || command.action() == null || command.action().isBlank()) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
        validateTraceparent(traceparent);
        String decisionReason = reason == null ? command.reason() : reason;
        boolean selfService = isSelfService(authentication);
        if (selfService) {
            if (!List.of("ACCEPT", "WITHDRAW").contains(command.action())) {
                throw new AdmissionException(AdmissionError.ACCESS_DENIED);
            }
            AdmissionAuthorization.requireSelfService(authentication, command.institutionId(),
                    applicantReference(applicationId, command.institutionId()));
        } else {
            AdmissionAuthorization.requireOperator(authentication, command.institutionId(), decisionReason);
        }
        requireKey(idempotencyKey);
        return inTransaction(connection -> {
            String intent = fingerprint(applicationId + ":" + command);
            Idempotent prior = claim(connection, "admissions.transition-application", command.institutionId(),
                    idempotencyKey, intent);
            if (prior != null) {
                return read(prior.resultJson(), AdmissionApplication.class);
            }
            AdmissionApplication current = load(connection, applicationId, command.institutionId());
            String next = nextState(current.state(), command.action());
            if (("START_REVIEW".equals(command.action()) || "VERIFY".equals(command.action()))
                    && (decisionReason == null || decisionReason.isBlank())) {
                throw new AdmissionException(AdmissionError.INVALID_REQUEST);
            }
            if ("VERIFY".equals(command.action())
                    && command.requestedItems() != null && !command.requestedItems().isEmpty()) {
                throw new AdmissionException(AdmissionError.INVALID_REQUEST);
            }
            if ("OFFER".equals(command.action())) {
                ensureVerified(connection, applicationId, command.institutionId());
            }
            List<String> requestedItems = command.requestedItems() == null
                    ? Collections.emptyList() : List.copyOf(command.requestedItems());
            if ("REQUEST_INFORMATION".equals(command.action()) && requestedItems.isEmpty()) {
                throw new AdmissionException(AdmissionError.INVALID_REQUEST);
            }
            Instant now = databaseNow();
            AdmissionApplication updated = new AdmissionApplication(current.applicationId(), current.institutionId(),
                    current.cycleId(), current.programmeId(), next, requestedItems, current.createdAt(), now);
            try (PreparedStatement update = connection.prepareStatement(
                    "update applications set state = ?, requested_items = cast(? as jsonb), updated_at = ? where application_id = ? and institution_id = ? and state = ?")) {
                update.setString(1, next);
                update.setString(2, json(requestedItems));
                update.setTimestamp(3, Timestamp.from(now));
                update.setObject(4, applicationId);
                update.setObject(5, command.institutionId());
                update.setString(6, current.state());
                if (update.executeUpdate() != 1) {
                    throw new AdmissionException(AdmissionError.IDEMPOTENCY_CONFLICT);
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "insert into application_transitions(transition_id, application_id, from_state, to_state, action, actor_subject, reason, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)")) {
                insert.setObject(1, UUID.randomUUID());
                insert.setObject(2, applicationId);
                insert.setString(3, current.state());
                insert.setString(4, next);
                insert.setString(5, command.action());
                insert.setString(6, authentication.getName());
                insert.setString(7, decisionReason);
                insert.setTimestamp(8, Timestamp.from(now));
                insert.executeUpdate();
            }
            if ("START_REVIEW".equals(command.action()) || "VERIFY".equals(command.action())) {
                recordVerification(connection, applicationId, command.institutionId(), authentication,
                        decisionReason, now);
            }
            audit(connection, authentication, "admissions.transition-application", applicationId,
                    command.institutionId(), "SUCCESS", decisionReason, correlationId, traceparent);
            saveResult(connection, "admissions.transition-application", command.institutionId(), idempotencyKey,
                    intent, json(updated));
            return updated;
        });
    }

    private AdmissionApplication load(Connection connection, UUID applicationId, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select application_id, institution_id, cycle_id, programme_id, state, requested_items::text, created_at, updated_at from applications where application_id = ? and institution_id = ? for update")) {
            statement.setObject(1, applicationId);
            statement.setObject(2, institutionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new AdmissionException(AdmissionError.RESOURCE_HIDDEN);
                }
                return readApplication(result);
            }
        }
    }

    private Enrolment existingEnrolment(Connection connection, UUID applicationId, UUID institutionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select enrolment_id, application_id, student_id, linkage_id, institution_id, "
                        + "operating_institution_id, awarding_institution_id, status, enrolled_at "
                        + "from enrolments where application_id = ? and institution_id = ?")) {
            statement.setObject(1, applicationId);
            statement.setObject(2, institutionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                return readEnrolment(result);
            }
        }
    }

    private Enrolment readEnrolment(ResultSet result) throws SQLException {
        return new Enrolment(result.getObject(1, UUID.class), result.getObject(2, UUID.class),
                result.getObject(3, UUID.class), result.getObject(4, UUID.class),
                result.getObject(5, UUID.class), result.getObject(6, UUID.class),
                result.getObject(7, UUID.class), result.getString(8), result.getTimestamp(9).toInstant());
    }

    private static void insertStudent(Connection connection, UUID studentId, UUID institutionId,
                                      UUID applicationId, Instant now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into students(student_id, institution_id, source_application_id, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?)")) {
            statement.setObject(1, studentId);
            statement.setObject(2, institutionId);
            statement.setObject(3, applicationId);
            statement.setTimestamp(4, Timestamp.from(now));
            statement.setTimestamp(5, Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    private static void insertLink(Connection connection, UUID linkageId, UUID applicationId, UUID studentId,
                                   UUID institutionId, Instant now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into application_student_links(linkage_id, application_id, student_id, institution_id, linked_at) "
                        + "values (?, ?, ?, ?, ?)")) {
            statement.setObject(1, linkageId);
            statement.setObject(2, applicationId);
            statement.setObject(3, studentId);
            statement.setObject(4, institutionId);
            statement.setTimestamp(5, Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    private static void insertEnrolment(Connection connection, Enrolment enrolment, String actorSubject)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into enrolments(enrolment_id, application_id, student_id, linkage_id, institution_id, "
                        + "operating_institution_id, awarding_institution_id, status, actor_subject, enrolled_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setObject(1, enrolment.enrolmentId());
            statement.setObject(2, enrolment.applicationId());
            statement.setObject(3, enrolment.studentId());
            statement.setObject(4, enrolment.linkageId());
            statement.setObject(5, enrolment.institutionId());
            statement.setObject(6, enrolment.operatingInstitutionId());
            statement.setObject(7, enrolment.awardingInstitutionId());
            statement.setString(8, enrolment.status());
            statement.setString(9, actorSubject);
            statement.setTimestamp(10, Timestamp.from(enrolment.enrolledAt()));
            statement.executeUpdate();
        }
    }

    private String applicantReference(UUID applicationId, UUID institutionId) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select applicant_reference from applications where application_id = ? and institution_id = ?")) {
            statement.setObject(1, applicationId);
            statement.setObject(2, institutionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new AdmissionException(AdmissionError.RESOURCE_HIDDEN);
                }
                return result.getString(1);
            }
        } catch (SQLException e) {
            throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
        }
    }

    private static boolean isSelfService(Authentication authentication) {
        return authentication != null
                && authentication.getRoles().stream().anyMatch(role -> role.equals("applicant") || role.equals("student"))
                && authentication.getRoles().stream().noneMatch(role ->
                role.equals("institution-operator") || role.equals("platform-super-admin"));
    }

    private static void ensureVerified(Connection connection, UUID applicationId, UUID institutionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select 1 from application_verification_decisions where application_id = ? and institution_id = ? and decision = 'VERIFIED' limit 1")) {
            statement.setObject(1, applicationId);
            statement.setObject(2, institutionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new AdmissionException(AdmissionError.INVALID_REQUEST);
                }
            }
        }
    }

    private static void recordVerification(Connection connection, UUID applicationId, UUID institutionId,
                                           Authentication authentication, String reason, Instant now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into application_verification_decisions(decision_id, application_id, institution_id, decision, result, actor_subject, reason, created_at) values (?, ?, ?, 'VERIFIED', 'COMPLETE', ?, ?, ?)")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, applicationId);
            statement.setObject(3, institutionId);
            statement.setString(4, authentication.getName());
            statement.setString(5, reason);
            statement.setTimestamp(6, Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    private void ensureOpenCycle(Connection connection, UUID cycleId, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select status, opens_at, closes_at from admission_cycles where cycle_id = ? and institution_id = ?")) {
            statement.setObject(1, cycleId);
            statement.setObject(2, institutionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next() || !"OPEN".equals(result.getString("status"))) {
                    throw new AdmissionException(AdmissionError.RESOURCE_HIDDEN);
                }
                Instant now = Instant.now();
                if (now.isBefore(result.getTimestamp("opens_at").toInstant())
                        || now.isAfter(result.getTimestamp("closes_at").toInstant())) {
                    throw new AdmissionException(AdmissionError.INVALID_REQUEST);
                }
            }
        }
    }

    static String nextState(String current, String action) {
        return switch (action) {
            case "START_REVIEW" -> require(current, "SUBMITTED", "UNDER_REVIEW");
            case "VERIFY" -> require(current, "UNDER_REVIEW", "UNDER_REVIEW");
            case "REQUEST_INFORMATION" -> require(current, "UNDER_REVIEW", "NEEDS_INFORMATION");
            case "RESUBMIT" -> require(current, "NEEDS_INFORMATION", "UNDER_REVIEW");
            case "WAITLIST" -> require(current, "UNDER_REVIEW", "WAITLISTED");
            case "OFFER" -> {
                if (!"UNDER_REVIEW".equals(current) && !"WAITLISTED".equals(current)) {
                    throw new AdmissionException(AdmissionError.INVALID_REQUEST);
                }
                yield "OFFERED";
            }
            case "REJECT" -> {
                if (!List.of("UNDER_REVIEW", "WAITLISTED").contains(current)) {
                    throw new AdmissionException(AdmissionError.INVALID_REQUEST);
                }
                yield "REJECTED";
            }
            case "ACCEPT" -> require(current, "OFFERED", "ACCEPTED");
            case "WITHDRAW" -> {
                if (List.of("REJECTED", "WITHDRAWN").contains(current)) {
                    throw new AdmissionException(AdmissionError.INVALID_REQUEST);
                }
                yield "WITHDRAWN";
            }
            default -> throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        };
    }

    private static String require(String current, String expected, String next) {
        if (!expected.equals(current)) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
        return next;
    }

    private static Instant databaseNow() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private void insertCycle(Connection connection, AdmissionCycle cycle) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into admission_cycles(cycle_id, institution_id, name, opens_at, closes_at, status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setObject(1, cycle.cycleId());
            statement.setObject(2, cycle.institutionId());
            statement.setString(3, cycle.name());
            statement.setTimestamp(4, Timestamp.from(cycle.opensAt()));
            statement.setTimestamp(5, Timestamp.from(cycle.closesAt()));
            statement.setString(6, cycle.status());
            Instant now = databaseNow();
            statement.setTimestamp(7, Timestamp.from(now));
            statement.setTimestamp(8, Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    private void insertApplication(Connection connection, AdmissionApplication application,
                                   String applicantReference) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into applications(application_id, institution_id, cycle_id, programme_id, applicant_reference, state, requested_items, created_at, updated_at) values (?, ?, ?, ?, ?, ?, '[]'::jsonb, ?, ?)")) {
            statement.setObject(1, application.applicationId());
            statement.setObject(2, application.institutionId());
            statement.setObject(3, application.cycleId());
            statement.setObject(4, application.programmeId());
            statement.setString(5, applicantReference);
            statement.setString(6, application.state());
            statement.setTimestamp(7, Timestamp.from(application.createdAt()));
            statement.setTimestamp(8, Timestamp.from(application.updatedAt()));
            statement.executeUpdate();
        }
    }

    private void outbox(Connection connection, AdmissionApplication application, Authentication authentication,
                        String dataSubjectRef, UUID correlationId, UUID causationId, String traceparent)
            throws SQLException {
        UUID eventId = UUID.randomUUID();
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", eventId);
        event.put("type", "student.application.submitted");
        event.put("source", "admissions-student-service");
        event.put("time", databaseNow());
        event.put("subject", "application/" + application.applicationId());
        event.put("schemaVersion", "v1");
        event.put("aggregateId", application.applicationId());
        event.put("institutionId", application.institutionId());
        event.put("actorId", authentication.getName());
        event.put("correlationId", correlationId);
        event.put("causationId", causationId);
        event.put("datacontenttype", "application/json");
        if (traceparent != null && !traceparent.isBlank()) {
            event.put("traceparent", traceparent);
        }
        event.put("dataschema", "https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json");
        event.put("privacy", privacyEnvelope(application, dataSubjectRef));
        event.put("data", Map.of("applicationId", application.applicationId(),
                "institutionId", application.institutionId(), "cycleId", application.cycleId(),
                "programmeId", application.programmeId()));
        validateApplicationSubmittedEvent(event);
        String payload = json(event);
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, correlation_id, traceparent) values (?, ?, ?, cast(? as jsonb), 0, ?, ?, ?)")) {
            statement.setObject(1, eventId);
            statement.setString(2, "student.application.v1");
            statement.setString(3, application.applicationId().toString());
            statement.setString(4, payload);
            statement.setTimestamp(5, Timestamp.from(databaseNow()));
            statement.setObject(6, correlationId);
            statement.setString(7, traceparent);
            statement.executeUpdate();
        }
    }

    private void outboxEnrolled(Connection connection, Enrolment enrolment, Authentication authentication,
                                UUID correlationId, UUID causationId, String traceparent) throws SQLException {
        UUID eventId = UUID.randomUUID();
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", eventId);
        event.put("type", "student.enrolled");
        event.put("source", "admissions-student-service");
        event.put("time", enrolment.enrolledAt());
        event.put("subject", "student/" + enrolment.studentId());
        event.put("schemaVersion", "v1");
        event.put("aggregateId", enrolment.studentId());
        event.put("institutionId", enrolment.institutionId());
        event.put("actorId", authentication.getName());
        event.put("correlationId", correlationId);
        event.put("causationId", causationId);
        event.put("datacontenttype", "application/json");
        if (traceparent != null && !traceparent.isBlank()) {
            event.put("traceparent", traceparent);
        }
        event.put("dataschema", "https://contracts.placementportal.local/json-schema/v1/student-enrolled-event.schema.json");
        event.put("privacy", enrolledPrivacy(enrolment));
        event.put("data", Map.of("studentId", enrolment.studentId(), "institutionId", enrolment.institutionId(),
                "applicationId", enrolment.applicationId(), "enrolmentId", enrolment.enrolmentId(),
                "linkageId", enrolment.linkageId(), "operatingInstitutionId", enrolment.operatingInstitutionId(),
                "awardingInstitutionId", enrolment.awardingInstitutionId()));
        validateStudentEnrolledEvent(event);
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, correlation_id, traceparent) "
                        + "values (?, ?, ?, cast(? as jsonb), 0, ?, ?, ?)")) {
            statement.setObject(1, eventId);
            statement.setString(2, "student.enrolled.v1");
            statement.setString(3, enrolment.studentId().toString());
            statement.setString(4, json(event));
            statement.setTimestamp(5, Timestamp.from(enrolment.enrolledAt()));
            statement.setObject(6, correlationId);
            statement.setString(7, traceparent);
            statement.executeUpdate();
        }
    }

    private Map<String, Object> enrolledPrivacy(Enrolment enrolment) {
        Map<String, Object> privacy = new LinkedHashMap<>();
        privacy.put("purpose", "academic-administration");
        privacy.put("jurisdiction", "IN_DPDP");
        privacy.put("legalBasis", "requested-service");
        privacy.put("noticeVersion", "v1");
        privacy.put("retentionClass", "academic-statutory");
        privacy.put("institutionId", enrolment.institutionId());
        privacy.put("installationRegion", installationRegion);
        privacy.put("dataSubjectRef", "student:" + enrolment.studentId());
        privacy.put("processingRestriction", "NONE");
        return privacy;
    }

    private Map<String, Object> privacyEnvelope(AdmissionApplication application, String dataSubjectRef) {
        Map<String, Object> privacy = new LinkedHashMap<>();
        privacy.put("purpose", "admissions");
        privacy.put("jurisdiction", "IN_DPDP");
        privacy.put("legalBasis", "requested-service");
        privacy.put("noticeVersion", "v1");
        privacy.put("retentionClass", "admissions-active");
        privacy.put("institutionId", application.institutionId());
        privacy.put("installationRegion", installationRegion);
        privacy.put("dataSubjectRef", dataSubjectRef);
        privacy.put("processingRestriction", "NONE");
        return privacy;
    }

    private void validateDocumentReferences(Connection connection, ApplicationCommand command) throws SQLException {
        if (command.documentIds() == null || command.documentIds().isEmpty()) {
            return;
        }
        if (command.documentIds().size() > 50
                || command.documentIds().size() != new HashSet<>(command.documentIds()).size()) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select applicant_reference, applicant_reference_hash, scan_status, expires_at "
                        + "from document_references where document_id = ? and institution_id = ? for share")) {
            for (UUID documentId : command.documentIds()) {
                if (documentId == null) {
                    throw new AdmissionException(AdmissionError.INVALID_REQUEST);
                }
                statement.setObject(1, documentId);
                statement.setObject(2, command.institutionId());
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new AdmissionException(AdmissionError.ACCESS_DENIED);
                    }
                    String applicantReference = result.getString("applicant_reference");
                    String applicantHash = result.getString("applicant_reference_hash");
                    boolean applicantMatches = command.applicantReference().equals(applicantReference)
                            || applicantHash != null && fingerprint(command.applicantReference()).equals(applicantHash);
                    if (!applicantMatches
                            || !"CLEAN".equals(result.getString("scan_status"))
                            || !result.getTimestamp("expires_at").toInstant().isAfter(Instant.now())) {
                        throw new AdmissionException(AdmissionError.ACCESS_DENIED);
                    }
                }
            }
        }
    }

    private void linkDocuments(Connection connection, AdmissionApplication application, List<UUID> documentIds)
            throws SQLException {
        if (documentIds == null || documentIds.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into application_documents(application_id, document_id, institution_id, linked_at) values (?, ?, ?, ?)")) {
            for (UUID documentId : documentIds) {
                statement.setObject(1, application.applicationId());
                statement.setObject(2, documentId);
                statement.setObject(3, application.institutionId());
                statement.setTimestamp(4, Timestamp.from(databaseNow()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    static void validateApplicationSubmittedEvent(Map<String, Object> event) {
        List<String> required = List.of("specversion", "id", "type", "source", "time", "subject",
                "schemaVersion", "aggregateId", "institutionId", "actorId", "correlationId", "causationId",
                "datacontenttype", "dataschema", "privacy", "data");
        if (!event.keySet().containsAll(required)
                || !event.keySet().stream().allMatch(key -> required.contains(key) || "traceparent".equals(key))
                || !"1.0".equals(event.get("specversion"))
                || !"student.application.submitted".equals(event.get("type"))
                || !"admissions-student-service".equals(event.get("source"))
                || !(event.get("id") instanceof UUID)
                || !(event.get("time") instanceof Instant)
                || !(event.get("aggregateId") instanceof UUID)
                || !(event.get("institutionId") instanceof UUID)
                || !(event.get("actorId") instanceof String actor) || actor.isBlank()
                || !(event.get("correlationId") instanceof UUID)
                || !(event.get("causationId") instanceof UUID)
                || !"v1".equals(event.get("schemaVersion"))
                || !"application/json".equals(event.get("datacontenttype"))
                || !(event.get("dataschema") instanceof String schema)
                || !"https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json".equals(schema)
                || !(event.get("subject") instanceof String subject) || !subject.startsWith("application/")
                || !(event.get("privacy") instanceof Map<?, ?> privacy)
                || !privacy.keySet().containsAll(List.of("purpose", "jurisdiction", "legalBasis", "noticeVersion",
                "retentionClass", "institutionId", "installationRegion", "dataSubjectRef", "processingRestriction"))
                || !privacyMatchesInstitution(privacy, (UUID) event.get("institutionId"))
                || !(event.get("data") instanceof Map<?, ?> data)
                || !data.keySet().equals(Map.of("applicationId", true, "institutionId", true, "cycleId", true,
                "programmeId", true).keySet())
                || !subjectMatchesAggregate(subject, (UUID) event.get("aggregateId"))
                || !uuidDataMatchesApplication(data, (UUID) event.get("aggregateId"),
                (UUID) event.get("institutionId"))) {
            throw new AdmissionException(AdmissionError.UNEXPECTED);
        }
        if (event.containsKey("traceparent") && !(event.get("traceparent") instanceof String traceparent
                && traceparent.matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$"))) {
            throw new AdmissionException(AdmissionError.UNEXPECTED);
        }
    }

    private static boolean subjectMatchesAggregate(String subject, UUID aggregateId) {
        return subject.equals("application/" + aggregateId);
    }

    private static boolean uuidDataMatchesApplication(Map<?, ?> data, UUID applicationId, UUID institutionId) {
        return data.values().stream().allMatch(value -> value instanceof UUID)
                && applicationId.equals(data.get("applicationId"))
                && institutionId.equals(data.get("institutionId"));
    }

    private static boolean privacyMatchesInstitution(Map<?, ?> privacy, UUID institutionId) {
        return privacy.keySet().stream().allMatch(key -> key instanceof String)
                && privacy.keySet().equals(Map.of("purpose", true, "jurisdiction", true, "legalBasis", true,
                "noticeVersion", true, "retentionClass", true, "institutionId", true,
                "installationRegion", true, "dataSubjectRef", true, "processingRestriction", true).keySet())
                && privacy.values().stream().allMatch(value -> value instanceof String || value instanceof UUID)
                && institutionId.equals(privacy.get("institutionId"))
                && List.of("IN_DPDP", "EU_GDPR", "IN_AND_EU").contains(privacy.get("jurisdiction"))
                && List.of("IN", "EU").contains(privacy.get("installationRegion"))
                && List.of("NONE", "RESTRICTED", "OBJECTED").contains(privacy.get("processingRestriction"));
    }

    static void validateStudentEnrolledEvent(Map<String, Object> event) {
        List<String> required = List.of("specversion", "id", "type", "source", "time", "subject",
                "schemaVersion", "aggregateId", "institutionId", "actorId", "correlationId", "causationId",
                "datacontenttype", "dataschema", "privacy", "data");
        if (!event.keySet().containsAll(required)
                || !event.keySet().stream().allMatch(key -> required.contains(key) || "traceparent".equals(key))
                || !"1.0".equals(event.get("specversion"))
                || !"student.enrolled".equals(event.get("type"))
                || !"admissions-student-service".equals(event.get("source"))
                || !(event.get("id") instanceof UUID)
                || !(event.get("time") instanceof Instant)
                || !(event.get("aggregateId") instanceof UUID)
                || !(event.get("institutionId") instanceof UUID)
                || !(event.get("actorId") instanceof String actor) || actor.isBlank()
                || !(event.get("correlationId") instanceof UUID)
                || !(event.get("causationId") instanceof UUID)
                || !"v1".equals(event.get("schemaVersion"))
                || !"application/json".equals(event.get("datacontenttype"))
                || !"https://contracts.placementportal.local/json-schema/v1/student-enrolled-event.schema.json"
                .equals(event.get("dataschema"))
                || !(event.get("subject") instanceof String subject)
                || !subject.matches("^student/[0-9a-f-]{36}$")
                || !(event.get("privacy") instanceof Map<?, ?> privacy)
                || !privacy.keySet().containsAll(List.of("purpose", "jurisdiction", "legalBasis", "noticeVersion",
                "retentionClass", "institutionId", "installationRegion", "dataSubjectRef", "processingRestriction"))
                || !(event.get("data") instanceof Map<?, ?> data)
                || !data.keySet().equals(Map.of("studentId", true, "institutionId", true, "applicationId", true,
                "enrolmentId", true, "linkageId", true, "operatingInstitutionId", true,
                "awardingInstitutionId", true).keySet())
                || data.values().stream().anyMatch(value -> !(value instanceof UUID))) {
            throw new AdmissionException(AdmissionError.UNEXPECTED);
        }
        if (event.containsKey("traceparent") && !(event.get("traceparent") instanceof String traceparent
                && traceparent.matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$"))) {
            throw new AdmissionException(AdmissionError.UNEXPECTED);
        }
    }

    private static UUID causationId(String idempotencyKey) {
        return causationId("admissions.submit-application", idempotencyKey);
    }

    private static UUID causationId(String operation, String idempotencyKey) {
        return UUID.nameUUIDFromBytes((operation + ":" + idempotencyKey)
                .getBytes(StandardCharsets.UTF_8));
    }

    private void audit(Connection connection, Authentication authentication, String action, UUID target,
                       UUID institutionId, String outcome, String reason, UUID correlationId) throws SQLException {
        audit(connection, authentication, action, target, institutionId, outcome, reason, correlationId, null);
    }

    private void audit(Connection connection, Authentication authentication, String action, UUID target,
                       UUID institutionId, String outcome, String reason, UUID correlationId,
                       String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into audit_records(audit_id, actor_subject, action, target_id, institution_id, outcome, reason, correlation_id, traceparent, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, authentication == null ? "unknown" : authentication.getName());
            statement.setString(3, action);
            statement.setObject(4, target);
            statement.setObject(5, institutionId);
            statement.setString(6, outcome);
            statement.setString(7, reason);
            statement.setObject(8, correlationId == null ? UUID.randomUUID() : correlationId);
            statement.setString(9, traceparent);
            statement.setTimestamp(10, Timestamp.from(databaseNow()));
            statement.executeUpdate();
        }
    }

    private static void validateTraceparent(String traceparent) {
        if (traceparent != null && !traceparent.isBlank()
                && !traceparent.matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
    }

    private Idempotent claim(Connection connection, String operation, UUID institutionId, String key, String intent)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "insert into idempotency_records(operation, institution_id, idempotency_key, intent_hash, result_json, created_at) values (?, ?, ?, ?, '{}'::jsonb, ?) on conflict (operation, institution_id, idempotency_key) do nothing")) {
            insert.setString(1, operation);
            insert.setObject(2, institutionId);
            insert.setString(3, key);
            insert.setString(4, intent);
            insert.setTimestamp(5, Timestamp.from(databaseNow()));
            if (insert.executeUpdate() == 1) {
                return null;
            }
        }
        try (PreparedStatement select = connection.prepareStatement(
                "select intent_hash, result_json::text from idempotency_records where operation = ? and institution_id = ? and idempotency_key = ?")) {
            select.setString(1, operation);
            select.setObject(2, institutionId);
            select.setString(3, key);
            try (ResultSet result = select.executeQuery()) {
                if (!result.next()) {
                    throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
                }
                if (!intent.equals(result.getString("intent_hash"))) {
                    throw new AdmissionException(AdmissionError.IDEMPOTENCY_CONFLICT);
                }
                String json = result.getString("result_json");
                if ("{}".equals(json)) {
                    throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
                }
                return new Idempotent(result.getString("intent_hash"), json);
            }
        }
    }


    private static void saveResult(Connection connection, String operation, UUID institutionId, String key,
                                   String intent, String result) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "update idempotency_records set result_json = cast(? as jsonb) where operation = ? and institution_id = ? and idempotency_key = ? and intent_hash = ?")) {
            update.setString(1, result);
            update.setString(2, operation);
            update.setObject(3, institutionId);
            update.setString(4, key);
            update.setString(5, intent);
            update.executeUpdate();
        }
    }

    private AdmissionApplication readApplication(ResultSet result) throws SQLException {
        try {
            List<String> items = objectMapper.readValue(result.getString(6), STRING_LIST);
            return new AdmissionApplication(result.getObject(1, UUID.class), result.getObject(2, UUID.class),
                    result.getObject(3, UUID.class), result.getObject(4, UUID.class), result.getString(5), items,
                    result.getTimestamp(7).toInstant(), result.getTimestamp(8).toInstant());
        } catch (JsonProcessingException e) {
            throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
        }
    }

    private static void requireKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new AdmissionException(AdmissionError.IDEMPOTENCY_KEY_INVALID);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AdmissionException(AdmissionError.UNEXPECTED);
        }
    }

    private <T> T read(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
        }
    }

    private static String fingerprint(Object value) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(value.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AdmissionException(AdmissionError.UNEXPECTED);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format("%02x", value));
        }
        return builder.toString();
    }

    private <T> T inTransaction(SqlWork<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                T result = work.apply(connection);
                connection.commit();
                return result;
            } catch (RuntimeException | SQLException e) {
                connection.rollback();
                if (e instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
            }
        } catch (SQLException e) {
            throw new AdmissionException(AdmissionError.DATABASE_UNAVAILABLE);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T apply(Connection connection) throws SQLException;
    }

    private record Idempotent(String intentHash, String resultJson) {
    }
}
