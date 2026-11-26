package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Singleton
public class AuditSearchService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final Duration MAX_RANGE = Duration.ofDays(31);

    private final DataSource dataSource;
    private final AuthorizationService authorizationService;

    public AuditSearchService(DataSource dataSource, AuthorizationService authorizationService) {
        this.dataSource = dataSource;
        this.authorizationService = authorizationService;
    }

    @Transactional
    public AuditPage search(Authentication authentication, int requestedLimit, String cursor,
                            String fromValue, String toValue, String actorIssuer, String actorSubject,
                            String action, String outcome, UUID correlationId, String traceparent,
                            UUID institutionId, String scope, String reason, UUID requestCorrelation,
                            String requestTraceparent) {
        validateTraceparent(traceparent);
        authorizationService.requireGlobalRead(authentication, reason);
        int limit = validateLimit(requestedLimit);
        Instant from = parseInstant(fromValue);
        Instant to = parseInstant(toValue);
        if (!to.isAfter(from) || Duration.between(from, to).compareTo(MAX_RANGE) > 0) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        validateText(actorIssuer, 500);
        validateText(actorSubject, 500);
        validateText(action, 200);
        if (outcome != null && !outcome.equals("SUCCESS") && !outcome.equals("DENIED")) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        if (scope != null && !scope.equals("GLOBAL_PROVIDER") && !scope.equals("INSTITUTION")) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        String effectiveScope = scope == null ? "GLOBAL_PROVIDER" : scope;
        if ((effectiveScope.equals("GLOBAL_PROVIDER") && institutionId != null)
                || (effectiveScope.equals("INSTITUTION") && institutionId == null)) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        Cursor after = parseCursor(cursor);

        List<Object> parameters = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                select audit_id, actor_issuer, actor_subject, actor_id, action, outcome, target_id,
                       scope_type, scope_institution_id, correlation_id, traceparent, created_at
                from audit_records
                where scope_type is not null and actor_issuer is not null and actor_subject is not null
                    and created_at >= ? and created_at < ?
                """);
        parameters.add(from);
        parameters.add(to);
        appendFilter(sql, parameters, "actor_issuer", actorIssuer);
        appendFilter(sql, parameters, "actor_subject", actorSubject);
        appendFilter(sql, parameters, "action", action);
        appendFilter(sql, parameters, "outcome", outcome);
        appendFilter(sql, parameters, "correlation_id", correlationId);
        appendFilter(sql, parameters, "traceparent", traceparent);
        appendFilter(sql, parameters, "scope_institution_id", institutionId);
        appendFilter(sql, parameters, "scope_type", effectiveScope);
        if (after != null) {
            sql.append(" and (created_at < ? or (created_at = ? and audit_id < ?))");
            parameters.add(after.createdAt());
            parameters.add(after.createdAt());
            parameters.add(after.auditId());
        }
        sql.append(" order by created_at desc, audit_id desc limit ?");
        parameters.add(limit + 1);

        List<AuditRecord> records = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, parameters);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    records.add(read(result));
                }
            }
            boolean hasNext = records.size() > limit;
            if (hasNext) {
                records = new ArrayList<>(records.subList(0, limit));
            }
            String nextCursor = hasNext ? encodeCursor(records.get(records.size() - 1)) : null;
            insertSearchAudit(connection, authentication, reason, requestCorrelation, requestTraceparent);
            return new AuditPage(records, limit, nextCursor, hasNext);
        } catch (SQLException exception) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, exception);
        }
    }

    private static int validateLimit(int requestedLimit) {
        if (requestedLimit < 1 || requestedLimit > MAX_PAGE_SIZE) {
            throw new InstitutionService.InvalidRequestException(PlatformError.PAGINATION_INVALID);
        }
        return requestedLimit;
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException exception) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
    }

    private static void validateText(String value, int maxLength) {
        if (value != null && (value.isBlank() || value.length() > maxLength)) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
    }

    private static void validateTraceparent(String value) {
        if (value != null && !PlatformContextValidator.validTraceparent(value)) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
    }

    private static Cursor parseCursor(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (RuntimeException exception) {
            throw new InstitutionService.InvalidRequestException(PlatformError.INVALID_CURSOR);
        }
    }

    private static String encodeCursor(AuditRecord record) {
        String value = record.createdAt() + "|" + record.auditId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void appendFilter(StringBuilder sql, List<Object> parameters, String column, Object value) {
        if (value != null && (!(value instanceof String string) || !string.isBlank())) {
            sql.append(" and ").append(column).append(" = ?");
            parameters.add(value);
        }
    }

    private static void bind(PreparedStatement statement, List<Object> parameters) throws SQLException {
        for (int index = 0; index < parameters.size(); index++) {
            Object parameter = parameters.get(index);
            if (parameter instanceof Instant instant) {
                statement.setTimestamp(index + 1, Timestamp.from(instant));
            } else {
                statement.setObject(index + 1, parameter);
            }
        }
    }

    private static AuditRecord read(ResultSet result) throws SQLException {
        return new AuditRecord(result.getObject("audit_id", UUID.class), result.getString("actor_issuer"),
                result.getString("actor_subject") == null ? result.getString("actor_id") : result.getString("actor_subject"),
                result.getString("action"), result.getString("outcome"), result.getObject("target_id", UUID.class),
                result.getString("scope_type"), result.getObject("scope_institution_id", UUID.class),
                result.getObject("correlation_id", UUID.class), result.getString("traceparent"),
                result.getTimestamp("created_at").toInstant());
    }

    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public void recordDenied(Authentication authentication, String reason, UUID correlationId, String traceparent) {
        authorizationService.principal(authentication);
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement("""
                insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, outcome,
                    reason, correlation_id, traceparent, created_at, scope_type)
                values (?, ?, ?, ?, 'audit.search', 'DENIED', ?, ?, ?, now(), 'GLOBAL_PROVIDER')
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, authentication.getName());
            statement.setString(3, authentication.getAttributes().get("iss").toString());
            statement.setString(4, authentication.getName());
            statement.setString(5, reason);
            statement.setObject(6, correlationId);
            statement.setString(7, traceparent);
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, exception);
        }
    }

    private static void insertSearchAudit(Connection connection, Authentication authentication, String reason,
                                          UUID correlationId, String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, outcome,
                    reason, correlation_id, traceparent, created_at, scope_type)
                values (?, ?, ?, ?, 'audit.search', 'SUCCESS', ?, ?, ?, now(), 'GLOBAL_PROVIDER')
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, authentication.getName());
            statement.setString(3, authentication.getAttributes().get("iss").toString());
            statement.setString(4, authentication.getName());
            statement.setString(5, reason);
            statement.setObject(6, correlationId);
            statement.setString(7, traceparent);
            statement.executeUpdate();
        }
    }

    private record Cursor(Instant createdAt, UUID auditId) {
    }
}
