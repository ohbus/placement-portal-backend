package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonParser;
import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.Topic;
import io.micronaut.scheduling.annotation.Scheduled;
import io.micronaut.security.authentication.Authentication;
import jakarta.transaction.Transactional;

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
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@KafkaListener(groupId = "platform-access-authorization", offsetReset = OffsetReset.EARLIEST)
public class AuthorizationProjectionListener {
    private static final String CONSUMER = "platform-access-authorization";
    private static final int RETRY_BATCH_SIZE = 20;
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern DATE_TIME_PATTERN = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})$");
    private static final Pattern TRACEPARENT_PATTERN = Pattern.compile(
            "^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
    private static final Set<String> ENVELOPE_FIELDS = Set.of(
            "specversion", "id", "type", "source", "time", "subject", "schemaVersion",
            "aggregateId", "institutionId", "actorId", "correlationId", "causationId",
            "datacontenttype", "traceparent", "data");

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final AuthorizationService authorizationService;

    public AuthorizationProjectionListener(DataSource dataSource, ObjectMapper objectMapper,
                                           AuthorizationService authorizationService) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService");
    }

    @Topic("identity.membership.v1")
    @Transactional
    public void membershipChanged(String payload) {
        project(payload, "membership");
    }

    @Topic("identity.role.v1")
    @Transactional
    public void roleChanged(String payload) {
        project(payload, "role");
    }

    @Topic("identity.permission.v1")
    @Transactional
    public void permissionChanged(String payload) {
        project(payload, "permission");
    }

    @Scheduled(fixedDelay = "${placementportal.authorization-projection.retry-interval:1s}")
    @Transactional
    void retryDueProjections() {
        for (RetryRow retry : selectDueRetries()) {
            String kind = projectionKind(retry.topic());
            if (kind == null) {
                deadLetterUnknownTopic(retry);
                continue;
            }
            try {
                validate(retry.payload(), kind);
            } catch (Exception ignored) {
                deadLetterCorruptRetry(retry);
                continue;
            }
            try {
                project(retry.payload(), kind);
            } catch (GovernedException e) {
                if (ErrorCatalog.DATABASE_UNAVAILABLE.equals(e.definition())) {
                    throw e;
                }
            }
        }
    }

    private List<RetryRow> selectDueRetries() {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            List<RetryRow> retries = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "select event_id, topic, payload::text from inbox_events "
                            + "where consumer=? and retry_status='RETRY_PENDING' "
                            + "and next_retry_at <= now() order by next_retry_at "
                            + "limit " + RETRY_BATCH_SIZE + " for update skip locked")) {
                statement.setString(1, CONSUMER);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        retries.add(new RetryRow(
                                result.getObject("event_id", UUID.class),
                                result.getString("topic"),
                                result.getString("payload")));
                    }
                }
            }
            connection.commit();
            return retries;
        } catch (SQLException e) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        }
    }

    private static String projectionKind(String topic) {
        return switch (topic) {
            case "identity.membership.v1" -> "membership";
            case "identity.role.v1" -> "role";
            case "identity.permission.v1" -> "permission";
            default -> null;
        };
    }

    private record RetryRow(UUID eventId, String topic, String payload) {
    }

    private record ParsedContext(UUID eventId, UUID correlationId, String traceparent) {
    }

    private record ValidatedEvent(UUID eventId, UUID correlationId, String traceparent, JsonNode data) {
    }

    private void project(String payload, String kind) {
        String topic = "identity." + kind + ".v1";
        ValidatedEvent event;
        try {
            event = validate(payload, kind);
        } catch (Exception ignored) {
            ParsedContext context = extractContext(payload);
            quarantine(payload, context.eventId(), topic, ErrorCatalog.EVENT_CORRUPT,
                    context.correlationId(), context.traceparent());
            return;
        }
        try {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                if (!claim(connection, event.eventId(), topic, payload,
                        event.correlationId(), event.traceparent())) {
                    connection.commit();
                    return;
                }
                switch (kind) {
                    case "membership" -> applyMembership(connection, event.data());
                    case "role" -> applyRole(connection, event.data());
                    case "permission" -> applyPermission(connection, event.data());
                    default -> throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "update inbox_events set retry_status='PROCESSED', processed_at=now(), processing_started_at=null, next_retry_at=null where event_id=? and consumer=?")) {
                    statement.setObject(1, event.eventId());
                    statement.setString(2, CONSUMER);
                    statement.executeUpdate();
                }
                updateWatermark(connection, event.eventId(), kind);
                connection.commit();
            }
        } catch (SQLException e) {
            recordFailureOrDatabaseUnavailable(event, topic, payload, ErrorCatalog.DATABASE_UNAVAILABLE);
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        } catch (GovernedException e) {
            recordFailureOrDatabaseUnavailable(event, topic, payload, e.definition());
            throw e;
        } catch (Exception e) {
            recordFailureOrDatabaseUnavailable(event, topic, payload, ErrorCatalog.EVENT_CORRUPT);
            throw new GovernedException(ErrorCatalog.EVENT_CORRUPT, e);
        }
    }

    private void quarantine(String payload, UUID eventId, String topic, ErrorDefinition definition,
                            UUID correlationId, String traceparent) {
        String rawPayload = payload == null ? "" : payload;
        String digest = payloadDigest(rawPayload);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            insertQuarantine(connection, rawPayload, eventId, topic, digest, definition,
                    correlationId, traceparent);
            connection.commit();
        } catch (SQLException e) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        }
    }

    private static void insertQuarantine(Connection connection, String rawPayload, UUID eventId, String topic,
                                         String digest, ErrorDefinition definition, UUID correlationId,
                                         String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into authorization_event_quarantine(
                    quarantine_id, event_id, consumer, topic, raw_payload, payload_digest,
                    error_code, error_name, attempts, max_attempts, retry_status,
                    dead_lettered_at, correlation_id, traceparent, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, 1, 5, 'DEAD_LETTERED', now(), ?, ?, now(), now())
                on conflict (consumer, topic, payload_digest) do update set
                    event_id = coalesce(excluded.event_id, authorization_event_quarantine.event_id),
                    raw_payload = excluded.raw_payload,
                    error_code = excluded.error_code,
                    error_name = excluded.error_name,
                    correlation_id = coalesce(excluded.correlation_id, authorization_event_quarantine.correlation_id),
                    traceparent = coalesce(excluded.traceparent, authorization_event_quarantine.traceparent),
                    attempts = least(authorization_event_quarantine.attempts + 1,
                        authorization_event_quarantine.max_attempts),
                    retry_status = 'DEAD_LETTERED',
                    dead_lettered_at = coalesce(authorization_event_quarantine.dead_lettered_at, now()),
                    updated_at = now()
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, eventId);
            statement.setString(3, CONSUMER);
            statement.setString(4, topic);
            statement.setString(5, rawPayload);
            statement.setString(6, digest);
            statement.setString(7, definition.code());
            statement.setString(8, definition.errorName());
            statement.setObject(9, correlationId);
            statement.setString(10, traceparent);
            statement.executeUpdate();
        }
    }

    private static String payloadDigest(String payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private ValidatedEvent validate(String payload, String kind) throws Exception {
        if (payload == null) {
            throw new IllegalArgumentException("event payload is required");
        }
        JsonNode envelope;
        try (JsonParser parser = objectMapper.getFactory().createParser(payload)) {
            envelope = objectMapper.readTree(parser);
            if (parser.nextToken() != null) {
                throw new IllegalArgumentException("event payload must contain one JSON value");
            }
        }
        if (envelope == null || !envelope.isObject()) {
            throw new IllegalArgumentException("event envelope must be an object");
        }
        rejectUnknownFields(envelope, ENVELOPE_FIELDS);
        requireConst(envelope, "specversion", "1.0");
        requireConst(envelope, "datacontenttype", "application/json");
        UUID eventId = requiredUuid(envelope, "id");
        requiredText(envelope, "source");
        requiredDateTime(envelope, "time");
        requiredText(envelope, "actorId");
        UUID aggregateId = requiredUuid(envelope, "aggregateId");
        UUID institutionId = requiredUuid(envelope, "institutionId");
        UUID correlationId = requiredUuid(envelope, "correlationId");
        UUID causationId = requiredUuid(envelope, "causationId");
        if (aggregateId == null || causationId == null) {
            throw new IllegalArgumentException("required UUID missing");
        }
        String traceparent = optionalTraceparent(envelope);
        String expectedType = "identity." + kind + ".changed";
        requireConst(envelope, "type", expectedType);
        requireConst(envelope, "subject", kind);
        requireConst(envelope, "schemaVersion", "v1");
        JsonNode data = envelope.get("data");
        if (data == null || !data.isObject()) {
            throw new IllegalArgumentException("event data must be an object");
        }
        validateProjectionData(data, kind, institutionId);
        return new ValidatedEvent(eventId, correlationId, traceparent, data);
    }

    private static void validateProjectionData(JsonNode data, String kind, UUID envelopeInstitutionId) {
        switch (kind) {
            case "membership" -> {
                rejectUnknownFields(data, Set.of("principalId", "institutionId", "roleId", "active"));
                requiredUuid(data, "principalId");
                UUID dataInstitutionId = requiredUuid(data, "institutionId");
                if (!envelopeInstitutionId.equals(dataInstitutionId)) {
                    throw new IllegalArgumentException("event institution scope mismatch");
                }
                requiredUuid(data, "roleId");
                requiredBoolean(data, "active");
            }
            case "role" -> {
                rejectUnknownFields(data, Set.of("roleId", "name", "active"));
                requiredUuid(data, "roleId");
                requiredText(data, "name");
                requiredBoolean(data, "active");
            }
            case "permission" -> {
                rejectUnknownFields(data, Set.of("permissionId", "capability", "active"));
                requiredUuid(data, "permissionId");
                requiredText(data, "capability");
                requiredBoolean(data, "active");
            }
            default -> throw new IllegalArgumentException("unsupported projection kind");
        }
    }

    private static void rejectUnknownFields(JsonNode object, Set<String> allowedFields) {
        object.fieldNames().forEachRemaining(field -> {
            if (!allowedFields.contains(field)) {
                throw new IllegalArgumentException("unknown event field");
            }
        });
    }

    private static void requireConst(JsonNode object, String field, String expected) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || !expected.equals(value.textValue())) {
            throw new IllegalArgumentException("invalid event constant");
        }
    }

    private static String requiredDateTime(JsonNode object, String field) {
        String value = requiredText(object, field);
        if (!DATE_TIME_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid date-time");
        }
        try {
            OffsetDateTime.parse(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid date-time", e);
        }
        return value;
    }

    private static String optionalTraceparent(JsonNode object) {
        JsonNode value = object.get("traceparent");
        if (value == null) {
            return null;
        }
        if (!value.isTextual() || !TRACEPARENT_PATTERN.matcher(value.textValue()).matches()) {
            throw new IllegalArgumentException("invalid traceparent");
        }
        return value.textValue();
    }

    private ParsedContext extractContext(String payload) {
        if (payload == null) {
            return new ParsedContext(null, null, null);
        }
        try {
            JsonNode envelope = objectMapper.readTree(payload);
            if (envelope == null || !envelope.isObject()) {
                return new ParsedContext(null, null, null);
            }
            return new ParsedContext(optionalUuid(envelope, "id"), optionalUuid(envelope, "correlationId"),
                    optionalTraceparentForQuarantine(envelope));
        } catch (Exception ignored) {
            return new ParsedContext(null, null, null);
        }
    }

    private static UUID optionalUuid(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || !UUID_PATTERN.matcher(value.textValue()).matches()) {
            return null;
        }
        return UUID.fromString(value.textValue());
    }

    private static String optionalTraceparentForQuarantine(JsonNode object) {
        JsonNode value = object.get("traceparent");
        return value != null && value.isTextual() && TRACEPARENT_PATTERN.matcher(value.textValue()).matches()
                ? value.textValue() : null;
    }

    private static UUID requiredUuid(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || !UUID_PATTERN.matcher(value.textValue()).matches()) {
            throw new IllegalArgumentException("missing UUID field: " + field);
        }
        return UUID.fromString(value.textValue());
    }

    private static String requiredText(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || value.textValue().isEmpty()) {
            throw new IllegalArgumentException("missing text field: " + field);
        }
        return value.textValue();
    }

    private static boolean requiredBoolean(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isBoolean()) {
            throw new IllegalArgumentException("missing boolean field: " + field);
        }
        return value.booleanValue();
    }

    private void recordFailureOrDatabaseUnavailable(
            ValidatedEvent event, String topic, String payload, ErrorDefinition definition) {
        try {
            recordFailure(event, topic, payload, definition);
        } catch (Exception failure) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, failure);
        }
    }

    private void recordFailure(ValidatedEvent event, String topic, String payload, ErrorDefinition definition)
            throws SQLException {
        if (event == null || payload == null || definition == null) {
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            String retryStatus;
            try (PreparedStatement statement = connection.prepareStatement("""
                     insert into inbox_events(
                         event_id, consumer, topic, payload, attempts, max_attempts,
                         retry_status, error_code, error_name, next_retry_at, last_failed_at, replay_eligible)
                     values (?, ?, ?, cast(? as jsonb), 1, 5, 'RETRY_PENDING', ?, ?,
                             now() + interval '2 seconds', now(), true)
                     on conflict (event_id, consumer) do update set
                         topic = excluded.topic,
                         payload = excluded.payload,
                         attempts = inbox_events.attempts + 1,
                         error_code = excluded.error_code,
                         error_name = excluded.error_name,
                         replay_eligible = true,
                         last_failed_at = now(),
                         retry_status = case
                             when inbox_events.attempts + 1 >= inbox_events.max_attempts
                                 then 'DEAD_LETTERED'
                             else 'RETRY_PENDING'
                         end,
                         next_retry_at = case
                             when inbox_events.attempts + 1 >= inbox_events.max_attempts
                                 then null
                             else now() + least(60, power(2, inbox_events.attempts)::integer) * interval '1 second'
                         end,
                         dead_lettered_at = case
                             when inbox_events.attempts + 1 >= inbox_events.max_attempts
                                 then now()
                             else null
                         end
                     returning retry_status
                     """)) {
            statement.setObject(1, event.eventId());
            statement.setString(2, CONSUMER);
            statement.setString(3, topic);
            statement.setString(4, payload);
            statement.setString(5, definition.code());
            statement.setString(6, definition.errorName());
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                retryStatus = result.getString(1);
            }
            }
            if ("DEAD_LETTERED".equals(retryStatus)) {
                insertQuarantine(connection, payload, event.eventId(), topic, payloadDigest(payload), definition,
                        event.correlationId(), event.traceparent());
            }
            connection.commit();
        }
    }

    private void deadLetterUnknownTopic(RetryRow retry) {
        ParsedContext context = extractContext(retry.payload());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            int updated;
            try (PreparedStatement statement = connection.prepareStatement("""
                    update inbox_events set attempts=least(max_attempts, greatest(attempts, 1)),
                        retry_status='DEAD_LETTERED', next_retry_at=null, processing_started_at=null,
                        dead_lettered_at=now(), error_code=?, error_name=?
                    where event_id=? and consumer=? and retry_status='RETRY_PENDING'
                    """)) {
                statement.setString(1, ErrorCatalog.EVENT_CORRUPT.code());
                statement.setString(2, ErrorCatalog.EVENT_CORRUPT.errorName());
                statement.setObject(3, retry.eventId());
                statement.setString(4, CONSUMER);
                updated = statement.executeUpdate();
            }
            if (updated == 1) {
                insertQuarantine(connection, retry.payload() == null ? "" : retry.payload(), retry.eventId(),
                        retry.topic(), payloadDigest(retry.payload() == null ? "" : retry.payload()),
                        ErrorCatalog.EVENT_CORRUPT, context.correlationId(), context.traceparent());
            }
            connection.commit();
        } catch (SQLException e) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        }
    }

    private void deadLetterCorruptRetry(RetryRow retry) {
        String rawPayload = retry.payload() == null ? "" : retry.payload();
        ParsedContext context = extractContext(retry.payload());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            int updated;
            try (PreparedStatement statement = connection.prepareStatement("""
                    update inbox_events set attempts=least(max_attempts, greatest(attempts, 1)),
                        retry_status='DEAD_LETTERED', next_retry_at=null, processing_started_at=null,
                        dead_lettered_at=now(), error_code=?, error_name=?
                    where event_id=? and consumer=? and retry_status='RETRY_PENDING'
                    """)) {
                statement.setString(1, ErrorCatalog.EVENT_CORRUPT.code());
                statement.setString(2, ErrorCatalog.EVENT_CORRUPT.errorName());
                statement.setObject(3, retry.eventId());
                statement.setString(4, CONSUMER);
                updated = statement.executeUpdate();
            }
            if (updated == 1) {
                insertQuarantine(connection, rawPayload, context.eventId(), retry.topic(),
                        payloadDigest(rawPayload), ErrorCatalog.EVENT_CORRUPT,
                        context.correlationId(), context.traceparent());
            }
            connection.commit();
        } catch (SQLException e) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        }
    }

    private boolean claim(Connection connection, UUID eventId, String topic, String payload,
                          UUID correlationId, String traceparent) throws Exception {
        boolean staleProcessing = false;
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into inbox_events(event_id, consumer, topic, payload, processed_at, retry_status, "
                        + "processing_started_at) values (?, ?, ?, cast(? as jsonb), null, 'PROCESSING', now()) "
                        + "on conflict (event_id, consumer) do nothing")) {
            statement.setObject(1, eventId);
            statement.setString(2, CONSUMER);
            statement.setString(3, topic);
            statement.setString(4, payload);
            if (statement.executeUpdate() == 1) {
                return true;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select topic, payload::text, retry_status, next_retry_at, processing_started_at, attempts, max_attempts from inbox_events "
                        + "where event_id=? and consumer=? for update")) {
            statement.setObject(1, eventId);
            statement.setString(2, CONSUMER);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return false;
                }
                String storedTopic = result.getString("topic");
                String storedPayload = result.getString("payload");
                JsonNode storedTree = storedPayload == null ? null : objectMapper.readTree(storedPayload);
                JsonNode incomingTree = objectMapper.readTree(payload);
                if (!topic.equals(storedTopic) || storedTree == null || !storedTree.equals(incomingTree)) {
                    try (PreparedStatement update = connection.prepareStatement(
                            "update inbox_events set retry_status='DEAD_LETTERED', next_retry_at=null, "
                                    + "processing_started_at=null, dead_lettered_at=now(), error_code=?, error_name=? "
                                    + "where event_id=? and consumer=?")) {
                        update.setString(1, ErrorCatalog.EVENT_CORRUPT.code());
                        update.setString(2, ErrorCatalog.EVENT_CORRUPT.errorName());
                        update.setObject(3, eventId);
                        update.setString(4, CONSUMER);
                        update.executeUpdate();
                    }
                    insertQuarantine(connection, payload, eventId, topic, payloadDigest(payload),
                            ErrorCatalog.EVENT_CORRUPT, correlationId, traceparent);
                    return false;
                }
                String retryStatus = result.getString("retry_status");
                Timestamp nextRetryAt = result.getTimestamp("next_retry_at");
                Timestamp processingStartedAt = result.getTimestamp("processing_started_at");
                int attempts = result.getInt("attempts");
                int maxAttempts = result.getInt("max_attempts");
                Instant now = Instant.now();
                staleProcessing = "PROCESSING".equals(retryStatus)
                        && processingStartedAt != null
                        && !processingStartedAt.toInstant().plusSeconds(300).isAfter(now);
                if ("PROCESSED".equals(retryStatus)
                        || "DEAD_LETTERED".equals(retryStatus)
                        || ("PROCESSING".equals(retryStatus)
                                && processingStartedAt != null
                                && processingStartedAt.toInstant().plusSeconds(300).isAfter(now))
                        || ("RETRY_PENDING".equals(retryStatus)
                                && nextRetryAt != null
                                && nextRetryAt.toInstant().isAfter(now))) {
                    return false;
                }
                if (staleProcessing && attempts + 1 >= maxAttempts) {
                    try (PreparedStatement update = connection.prepareStatement(
                            "update inbox_events set attempts=?, retry_status='DEAD_LETTERED', "
                                    + "dead_lettered_at=now(), processing_started_at=null, next_retry_at=null, "
                            + "replay_eligible=true, error_code=?, error_name=? "
                                    + "where event_id=? and consumer=?")) {
                        update.setInt(1, maxAttempts);
                        update.setString(2, ErrorCatalog.RETRY_EXHAUSTED.code());
                        update.setString(3, ErrorCatalog.RETRY_EXHAUSTED.errorName());
                        update.setObject(4, eventId);
                        update.setString(5, CONSUMER);
                        update.executeUpdate();
                    }
                    insertQuarantine(connection, payload, eventId, topic, payloadDigest(payload),
                            ErrorCatalog.RETRY_EXHAUSTED, correlationId, traceparent);
                    return false;
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "update inbox_events set attempts=attempts+?, topic=?, payload=cast(? as jsonb), processed_at=null, "
                        + "retry_status='PROCESSING', processing_started_at=now() "
                        + "where event_id=? and consumer=?")) {
            statement.setInt(1, staleProcessing ? 1 : 0);
            statement.setString(2, topic);
            statement.setString(3, payload);
            statement.setObject(4, eventId);
            statement.setString(5, CONSUMER);
            return statement.executeUpdate() == 1;
        }
    }

    private void replay(UUID eventId, ReplayAuthorization auth) {
        auth.requireAuditable();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            boolean deniedAuditCommitted = false;
            try {
                ReplayRow row = findReplayRow(connection, eventId);
                if (row == null) {
                    insertReplayAudit(connection, eventId, auth, "DENIED");
                    connection.commit();
                    deniedAuditCommitted = true;
                    throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                }
                if (!"DEAD_LETTERED".equals(row.retryStatus())) {
                    insertReplayAudit(connection, eventId, auth, "DENIED");
                    connection.commit();
                    deniedAuditCommitted = true;
                    throw new GovernedException(ErrorCatalog.DUPLICATE_EVENT);
                }
                if (!row.replayEligible()) {
                    insertReplayAudit(connection, eventId, auth, "DENIED");
                    connection.commit();
                    deniedAuditCommitted = true;
                    throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                }

                String kind = projectionKind(row.topic());
                if (kind == null) {
                    throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                }
                ValidatedEvent event = validate(row.payload(), kind);
                if (!event.eventId().equals(eventId)) {
                    throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "update inbox_events set retry_status='PROCESSING', processing_started_at=now(), "
                                + "processed_at=null where event_id=? and consumer=? and retry_status='DEAD_LETTERED'")) {
                    statement.setObject(1, eventId);
                    statement.setString(2, CONSUMER);
                    if (statement.executeUpdate() != 1) {
                        throw new GovernedException(ErrorCatalog.DUPLICATE_EVENT);
                    }
                }
                switch (kind) {
                    case "membership" -> applyMembership(connection, event.data());
                    case "role" -> applyRole(connection, event.data());
                    case "permission" -> applyPermission(connection, event.data());
                    default -> throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "update inbox_events set retry_status='PROCESSED', processed_at=now(), "
                                + "processing_started_at=null, next_retry_at=null where event_id=? and consumer=?")) {
                    statement.setObject(1, eventId);
                    statement.setString(2, CONSUMER);
                    statement.executeUpdate();
                }
                updateWatermark(connection, eventId, kind);
                try (PreparedStatement statement = connection.prepareStatement(
                        "update authorization_event_quarantine set retry_status='REPLAYED', replay_actor=?, "
                                + "replay_reason=?, replay_requested_at=coalesce(replay_requested_at, now()), "
                                + "replayed_at=now(), updated_at=now() "
                        + "where event_id=? and consumer=? and topic=? and raw_payload::jsonb = cast(? as jsonb) "
                                + "and retry_status='DEAD_LETTERED'")) {
                    statement.setString(1, auth.actorId());
                    statement.setString(2, auth.reason());
                    statement.setObject(3, eventId);
                    statement.setString(4, CONSUMER);
                    statement.setString(5, row.topic());
                    statement.setString(6, row.payload());
                    statement.executeUpdate();
                }
                insertReplayAudit(connection, eventId, auth, "SUCCESS");
                connection.commit();
            } catch (GovernedException e) {
                if (!deniedAuditCommitted) {
                    rollback(connection, e);
                    persistDeniedReplayAudit(eventId, auth);
                }
                throw e;
            } catch (SQLException e) {
                rollback(connection, e);
                GovernedException failure = new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
                persistDeniedReplayAudit(eventId, auth);
                throw failure;
            } catch (Exception e) {
                rollback(connection, e);
                GovernedException failure = new GovernedException(ErrorCatalog.EVENT_CORRUPT, e);
                persistDeniedReplayAudit(eventId, auth);
                throw failure;
            }
        } catch (SQLException e) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        }
    }

    public void replay(UUID eventId, Authentication authentication, String reason, UUID correlationId,
                       String traceparent) {
        replay(eventId, new ReplayAuthorization(authentication, authorizationService, reason, correlationId,
                traceparent));
    }

    private static ReplayRow findReplayRow(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select topic, payload::text, retry_status, replay_eligible from inbox_events "
                        + "where event_id=? and consumer=? for update")) {
            statement.setObject(1, eventId);
            statement.setString(2, CONSUMER);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new ReplayRow(result.getString("topic"), result.getString("payload"),
                        result.getString("retry_status"), result.getBoolean("replay_eligible")) : null;
            }
        }
    }

    private record ReplayRow(String topic, String payload, String retryStatus, boolean replayEligible) {
    }

    private static void insertReplayAudit(Connection connection, UUID eventId, ReplayAuthorization auth,
                                          String outcome) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, target_id,
                    outcome, reason, correlation_id, traceparent, created_at, scope_type)
                values (?, ?, ?, ?, 'authorization.projection.replay', ?, ?, ?, ?, ?, now(), 'GLOBAL_PROVIDER')
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, auth.actorId());
            statement.setString(3, auth.issuer());
            statement.setString(4, auth.subject());
            statement.setObject(5, eventId);
            statement.setString(6, outcome);
            statement.setString(7, auth.reason());
            statement.setObject(8, auth.correlationId());
            statement.setString(9, auth.traceparent());
            statement.executeUpdate();
        }
    }

    private void persistDeniedReplayAudit(UUID eventId, ReplayAuthorization auth) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                insertReplayAudit(connection, eventId, auth, "DENIED");
                connection.commit();
            } catch (SQLException e) {
                rollback(connection, e);
                throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
            }
        } catch (SQLException e) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        }
    }

    private static void rollback(Connection connection, Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    private static void updateWatermark(Connection connection, UUID eventId, String stream) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into authorization_projection_watermarks(consumer, stream, last_event_id, updated_at)
                values (?, ?, ?, now())
                on conflict (consumer, stream) do update set last_event_id = excluded.last_event_id,
                    updated_at = excluded.updated_at
                """)) {
            statement.setString(1, CONSUMER);
            statement.setString(2, stream);
            statement.setObject(3, eventId);
            statement.executeUpdate();
        }
    }

    private static void applyMembership(Connection connection, JsonNode data) throws Exception {
        UUID principalId = requiredUuid(data, "principalId");
        UUID institutionId = requiredUuid(data, "institutionId");
        UUID roleId = requiredUuid(data, "roleId");
        boolean active = requiredBoolean(data, "active");
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into memberships(membership_id, principal_id, institution_id, role_id, active, created_at)
                values (?, ?, ?, ?, ?, now())
                on conflict (principal_id, institution_id, role_id) do update set active = excluded.active
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, principalId);
            statement.setObject(3, institutionId);
            statement.setObject(4, roleId);
            statement.setBoolean(5, active);
            statement.executeUpdate();
        }
    }

    private static void applyRole(Connection connection, JsonNode data) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into roles(role_id, name, active) values (?, ?, ?)
                on conflict (role_id) do update set name = excluded.name, active = excluded.active
                """)) {
            statement.setObject(1, requiredUuid(data, "roleId"));
            statement.setString(2, requiredText(data, "name"));
            statement.setBoolean(3, requiredBoolean(data, "active"));
            statement.executeUpdate();
        }
    }

    private static void applyPermission(Connection connection, JsonNode data) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into permissions(permission_id, capability, active) values (?, ?, ?)
                on conflict (permission_id) do update set capability = excluded.capability, active = excluded.active
                """)) {
            statement.setObject(1, requiredUuid(data, "permissionId"));
            statement.setString(2, requiredText(data, "capability"));
            statement.setBoolean(3, requiredBoolean(data, "active"));
            statement.executeUpdate();
        }
    }
}
