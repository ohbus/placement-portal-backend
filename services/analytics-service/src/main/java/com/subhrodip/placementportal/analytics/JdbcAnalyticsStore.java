package com.subhrodip.placementportal.analytics;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.data.connection.annotation.Connectable;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.UUID;

@Singleton
@Connectable
public class JdbcAnalyticsStore implements AnalyticsStore {
    private final DataSource dataSource;

    public JdbcAnalyticsStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean claim(ProjectionEvent event) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "insert into analytics_events(event_id, institution_id, event_type, occurred_at, correlation_id, payload, processed) "
                             + "values (?, ?, ?, ?, ?, cast(? as jsonb), false) on conflict (event_id) do update "
                             + "set event_id = excluded.event_id where analytics_events.processed = false "
                             + "and analytics_events.institution_id = excluded.institution_id "
                             + "and analytics_events.event_type = excluded.event_type "
                             + "and analytics_events.occurred_at = excluded.occurred_at "
                             + "and analytics_events.correlation_id = excluded.correlation_id "
                             + "and analytics_events.payload = excluded.payload")) {
            statement.setObject(1, event.eventId());
            statement.setObject(2, event.institutionId());
            statement.setString(3, event.type());
            statement.setTimestamp(4, Timestamp.from(event.occurredAt()));
            statement.setObject(5, event.correlationId());
            statement.setString(6, JsonSupport.write(event.data()));
            return statement.executeUpdate() == 1;
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics storage unavailable");
        }
    }

    @Override
    public boolean claimReplay(ProjectionEvent event) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "update analytics_events set event_type = ?, occurred_at = ?, correlation_id = ?, "
                             + "payload = cast(? as jsonb), processed = false where event_id = ? "
                             + "and institution_id = ? and exists (select 1 from analytics_dlq where event_id = ?)")) {
            connection.setAutoCommit(false);
            try {
                statement.setString(1, event.type());
                statement.setTimestamp(2, Timestamp.from(event.occurredAt()));
                statement.setObject(3, event.correlationId());
                statement.setString(4, JsonSupport.write(event.data()));
                statement.setObject(5, event.eventId());
                statement.setObject(6, event.institutionId());
                statement.setObject(7, event.eventId());
                boolean claimed = statement.executeUpdate() == 1;
                connection.commit();
                return claimed;
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics storage unavailable");
        }
    }

    @Override
    public void apply(UUID institutionId, String kpiId, BigDecimal delta, ProjectionEvent event) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "insert into analytics_kpis(institution_id, kpi_id, value, last_event_at, freshness, last_event_id) "
                             + "values (?, ?, ?, ?, 'FRESH', ?) on conflict (institution_id, kpi_id) do update set "
                             + "value = analytics_kpis.value + excluded.value, last_event_at = greatest(analytics_kpis.last_event_at, excluded.last_event_at), "
                             + "freshness = 'FRESH', last_event_id = case when excluded.last_event_at >= analytics_kpis.last_event_at "
                             + "then excluded.last_event_id else analytics_kpis.last_event_id end")) {
            connection.setAutoCommit(false);
            try {
                lockInstitution(connection, institutionId);
                statement.setObject(1, institutionId);
                statement.setString(2, kpiId);
                statement.setBigDecimal(3, delta);
                statement.setTimestamp(4, Timestamp.from(event.occurredAt()));
                statement.setObject(5, event.eventId());
                statement.executeUpdate();
                markProcessed(connection, event);
                connection.commit();
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics storage unavailable");
        }
    }

    @Override
    public KpiSnapshot read(UUID institutionId, String kpiId, Instant now) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "select k.value, k.last_event_at, k.last_event_id, s.rebuild_state "
                             + "from (select cast(? as uuid) institution_id) i "
                             + "left join analytics_kpis k on k.institution_id = i.institution_id and k.kpi_id = ? "
                             + "left join analytics_projection_state s on s.institution_id = i.institution_id")) {
            statement.setObject(1, institutionId);
            statement.setString(2, kpiId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return new KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO, null,
                            AnalyticsProjectionService.freshness(null, now), null);
                }
                Timestamp timestamp = result.getTimestamp("last_event_at");
                Instant lastEventAt = timestamp == null ? null : timestamp.toInstant();
                BigDecimal value = result.getBigDecimal("value");
                String rebuildState = result.getString("rebuild_state");
                return new KpiSnapshot(kpiId, institutionId, value == null ? BigDecimal.ZERO : value, lastEventAt,
                        AnalyticsProjectionService.freshness(lastEventAt, now),
                        (UUID) result.getObject("last_event_id"),
                        lastEventAt == null ? null : Math.max(0, Duration.between(lastEventAt, now).getSeconds()),
                        rebuildState == null ? "IDLE" : rebuildState);
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics storage unavailable");
        }
    }

    @Override
    public void quarantine(ProjectionEvent event, String reason) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                lockInstitution(connection, event.institutionId());
                markProcessed(connection, event);
                try (PreparedStatement statement = connection.prepareStatement(
                        "insert into analytics_dlq(event_id, institution_id, payload, reason, created_at) "
                                + "values (?, ?, cast(? as jsonb), ?, now())")) {
                    statement.setObject(1, event.eventId());
                    statement.setObject(2, event.institutionId());
                    statement.setString(3, JsonSupport.write(event.data()));
                    statement.setString(4, reason);
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics storage unavailable");
        }
    }

    @Override
    public void quarantineAndAudit(ProjectionEvent event, String reason, AnalyticsScope scope) {
        if (scope == null) {
            quarantine(event, reason);
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                lockInstitution(connection, event.institutionId());
                markProcessed(connection, event);
                try (PreparedStatement statement = connection.prepareStatement(
                        "insert into analytics_dlq(event_id, institution_id, payload, reason, created_at) "
                                + "values (?, ?, cast(? as jsonb), ?, now())")) {
                    statement.setObject(1, event.eventId());
                    statement.setObject(2, event.institutionId());
                    statement.setString(3, JsonSupport.write(event.data()));
                    statement.setString(4, reason);
                    statement.executeUpdate();
                }
                insertOperationAudit(connection, "INGEST", event.institutionId(), event, scope, "QUARANTINED");
                connection.commit();
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics quarantine unavailable");
        }
    }

    @Override
    public void clear(UUID institutionId) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "delete from analytics_kpis where institution_id = ?")) {
            statement.setObject(1, institutionId);
            statement.executeUpdate();

        } catch (SQLException exception) {
            throw new AnalyticsException("analytics storage unavailable");
        }
    }

    @Override
    public void acknowledge(ProjectionEvent event) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                lockInstitution(connection, event.institutionId());
                markProcessed(connection, event);
                connection.commit();
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics storage unavailable");
        }
    }

    @Override
    public void rebuild(UUID institutionId, List<ProjectionEffect> effects) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                lockInstitution(connection, institutionId);
                Set<UUID> supplied = effects.stream().map(effect -> effect.event().eventId()).collect(Collectors.toSet());
                try (PreparedStatement history = connection.prepareStatement(
                        "select event_id from analytics_events e where institution_id = ? and processed = true "
                                + "and not exists (select 1 from analytics_dlq d where d.event_id = e.event_id)")) {
                    history.setObject(1, institutionId);
                    try (ResultSet events = history.executeQuery()) {
                        while (events.next()) {
                            if (!supplied.contains((UUID) events.getObject("event_id"))) {
                                throw new SQLException("rebuild history is incomplete");
                            }
                        }
                    }
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "delete from analytics_kpis where institution_id = ?")) {
                    delete.setObject(1, institutionId);
                    delete.executeUpdate();
                }
                for (ProjectionEffect effect : effects) {
                    ProjectionEvent event = effect.event();
                    try (PreparedStatement canonical = connection.prepareStatement(
                            "insert into analytics_events(event_id, institution_id, event_type, occurred_at, correlation_id, payload, processed) "
                                    + "values (?, ?, ?, ?, ?, cast(? as jsonb), true) on conflict (event_id) do update "
                                    + "set processed = true where analytics_events.institution_id = excluded.institution_id "
                                    + "and analytics_events.event_type = excluded.event_type "
                                    + "and analytics_events.occurred_at = excluded.occurred_at "
                                    + "and analytics_events.correlation_id = excluded.correlation_id "
                                    + "and analytics_events.payload = excluded.payload")) {
                        canonical.setObject(1, event.eventId());
                        canonical.setObject(2, institutionId);
                        canonical.setString(3, event.type());
                        canonical.setTimestamp(4, Timestamp.from(event.occurredAt()));
                        canonical.setObject(5, event.correlationId());
                        canonical.setString(6, JsonSupport.write(event.data()));
                        if (canonical.executeUpdate() != 1) {
                            throw new SQLException("rebuild event conflicts with canonical history");
                        }
                    }
                    try (PreparedStatement delete = connection.prepareStatement("delete from analytics_dlq where event_id = ?")) {
                        delete.setObject(1, event.eventId());
                        delete.executeUpdate();
                    }
                    if (effect.kpiId() != null) {
                        try (PreparedStatement aggregate = connection.prepareStatement(
                                "insert into analytics_kpis(institution_id, kpi_id, value, last_event_at, freshness, last_event_id) "
                                        + "values (?, ?, ?, ?, 'FRESH', ?) on conflict (institution_id, kpi_id) do update "
                                        + "set value = analytics_kpis.value + excluded.value, "
                                        + "last_event_at = greatest(analytics_kpis.last_event_at, excluded.last_event_at), "
                                        + "last_event_id = case when excluded.last_event_at >= analytics_kpis.last_event_at "
                                        + "then excluded.last_event_id else analytics_kpis.last_event_id end")) {
                            aggregate.setObject(1, institutionId);
                            aggregate.setString(2, effect.kpiId());
                            aggregate.setBigDecimal(3, effect.value());
                            aggregate.setTimestamp(4, Timestamp.from(event.occurredAt()));
                            aggregate.setObject(5, event.eventId());
                            aggregate.executeUpdate();
                        }
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics rebuild unavailable");
        }
    }

    @Override
    public void operation(String operation, UUID institutionId, ProjectionEvent event,
                          AnalyticsScope scope, String outcome) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                insertOperationAudit(connection, operation, institutionId, event, scope, outcome);
                if ("REBUILD".equals(operation)) {
                    try (PreparedStatement state = connection.prepareStatement(
                            "insert into analytics_projection_state(institution_id, rebuild_state, updated_at, active_rebuilds) "
                                    + "values (?, ?, now(), greatest(0, ?)) on conflict (institution_id) do update set "
                                    + "active_rebuilds = greatest(0, analytics_projection_state.active_rebuilds + ?), "
                                    + "rebuild_state = case when analytics_projection_state.active_rebuilds + ? > 0 "
                                    + "then 'RUNNING' else excluded.rebuild_state end, updated_at = now()")) {
                        state.setObject(1, institutionId);
                        state.setString(2, outcome);
                        int delta = "RUNNING".equals(outcome) ? 1 : -1;
                        state.setInt(3, delta);
                        state.setInt(4, delta);
                        state.setInt(5, delta);
                        state.executeUpdate();
                    }
                }
                connection.commit();
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AnalyticsException("analytics audit unavailable");
        }
    }

    private static void insertOperationAudit(Connection connection, String operation, UUID institutionId,
                                             ProjectionEvent event, AnalyticsScope scope, String outcome)
            throws SQLException {
        try (PreparedStatement audit = connection.prepareStatement(
                "insert into analytics_operation_audit(audit_id, operation, institution_id, event_id, "
                        + "correlation_id, issuer, subject, reason, outcome) values (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            audit.setObject(1, UUID.randomUUID());
            audit.setString(2, operation);
            audit.setObject(3, institutionId);
            audit.setObject(4, event == null ? null : event.eventId());
            audit.setObject(5, event == null ? null : event.correlationId());
            audit.setString(6, scope.issuer());
            audit.setString(7, scope.subject());
            audit.setString(8, scope.reason());
            audit.setString(9, outcome);
            audit.executeUpdate();
        }
    }

    private static void lockInstitution(Connection connection, UUID institutionId) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            lock.setString(1, institutionId.toString());
            lock.executeQuery().close();
        }
    }

    private static void markProcessed(Connection connection, ProjectionEvent event) throws SQLException {
        try (PreparedStatement processed = connection.prepareStatement(
                "update analytics_events set processed = true where event_id = ? and processed = false "
                        + "and institution_id = ? and event_type = ? and occurred_at = ? "
                        + "and correlation_id = ? and payload = cast(? as jsonb)")) {
            processed.setObject(1, event.eventId());
            processed.setObject(2, event.institutionId());
            processed.setString(3, event.type());
            processed.setTimestamp(4, Timestamp.from(event.occurredAt()));
            processed.setObject(5, event.correlationId());
            processed.setString(6, JsonSupport.write(event.data()));
            if (processed.executeUpdate() != 1) {
                throw new SQLException("analytics event claim expired");
            }
        }
        try (PreparedStatement delete = connection.prepareStatement("delete from analytics_dlq where event_id = ?")) {
            delete.setObject(1, event.eventId());
            delete.executeUpdate();
        }
    }

    private static final class JsonSupport {
        private static final ObjectMapper MAPPER = new ObjectMapper();

        private JsonSupport() {
        }

        static String write(Object value) {
            try {
                return MAPPER.writeValueAsString(value);
            } catch (JsonProcessingException exception) {
                throw new AnalyticsException("invalid event payload");
            }
        }
    }
}
