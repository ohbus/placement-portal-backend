package com.subhrodip.placementportal.academics;

import io.micrometer.core.instrument.Metrics;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

@Singleton
public final class AcademicInboxProcessor {
    private final DataSource dataSource;

    public AcademicInboxProcessor(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Claims an event once, then acknowledges only after the notification side effect commits. */
    public void process(UUID eventId, UUID institutionId, String eventType, String payload,
                        NotificationSink sink) {
        if (eventId == null || institutionId == null || blank(eventType) || payload == null || sink == null) {
            throw new AcademicException("ACADEMIC_INVALID_REQUEST", "inbox event is invalid");
        }
        if (!claim(eventId, institutionId, eventType, payload)) return;
        try {
            sink.notify(eventId, institutionId, eventType, payload);
            finish(eventId, "PROCESSED", null);
            Metrics.counter("placementportal_academics_inbox_total", "outcome", "processed").increment();
        } catch (RuntimeException failure) {
            fail(eventId, failure.getClass().getSimpleName());
            Metrics.counter("placementportal_academics_inbox_total", "outcome", "retry").increment();
            throw failure;
        }
    }

    private boolean claim(UUID eventId, UUID institutionId, String eventType, String payload) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "insert into academic_inbox(event_id,institution_id,event_type,payload,status,claimed_at) values (?,?,?,cast(? as jsonb),'PROCESSING',now()) "
                        + "on conflict (event_id) do update set status='PROCESSING', claimed_at=now() "
                        + "where (academic_inbox.status='RETRY_PENDING' and academic_inbox.available_at <= now()) "
                        + "or (academic_inbox.status='PROCESSING' and academic_inbox.claimed_at < now()-interval '5 minutes')")) {
            statement.setObject(1, eventId);
            statement.setObject(2, institutionId);
            statement.setString(3, eventType);
            statement.setString(4, payload);
            return statement.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "inbox is unavailable");
        }
    }

    private void finish(UUID eventId, String status, String error) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "update academic_inbox set status=?, claimed_at=null, processed_at=case when ?='PROCESSED' then now() else processed_at end, last_error=? where event_id=?")) {
            statement.setString(1, status);
            statement.setString(2, status);
            statement.setString(3, error);
            statement.setObject(4, eventId);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "inbox acknowledgement is unavailable");
        }
    }

    private void fail(UUID eventId, String error) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "update academic_inbox set attempts=attempts+1, status=case when attempts+1 >= max_attempts then 'DLQ' else 'RETRY_PENDING' end, "
                        + "available_at=now()+((least(60, power(2, attempts+1))) * interval '1 second'), claimed_at=null, last_error=? where event_id=?")) {
            statement.setString(1, error.length() > 500 ? error.substring(0, 500) : error);
            statement.setObject(2, eventId);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "inbox retry state is unavailable");
        }
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    @FunctionalInterface
    public interface NotificationSink {
        /** The event ID is the downstream deduplication key when a crash occurs after delivery. */
        void notify(UUID eventId, UUID institutionId, String eventType, String payload);
    }
}
