package com.subhrodip.placementportal.academics

import io.micrometer.core.instrument.Metrics
import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

@Singleton
class AcademicInboxProcessor(private val dataSource: DataSource) {
    fun process(eventId: UUID?, institutionId: UUID?, eventType: String?, payload: String?, sink: NotificationSink?) {
        if (eventId == null || institutionId == null || eventType.isNullOrBlank() || payload == null || sink == null) {
            throw AcademicException("ACADEMIC_INVALID_REQUEST", "inbox event is invalid")
        }
        if (!claim(eventId, institutionId, eventType, payload)) return
        try {
            sink.notify(eventId, institutionId, eventType, payload)
            finish(eventId, "PROCESSED", null)
            Metrics.counter("placementportal_academics_inbox_total", "outcome", "processed").increment()
        } catch (failure: RuntimeException) {
            fail(eventId, failure.javaClass.simpleName)
            Metrics.counter("placementportal_academics_inbox_total", "outcome", "retry").increment()
            throw failure
        }
    }

    private fun claim(eventId: UUID, institutionId: UUID, eventType: String, payload: String): Boolean {
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement("insert into academic_inbox(event_id,institution_id,event_type,payload,status,claimed_at) values (?,?,?,cast(? as jsonb),'PROCESSING',now()) on conflict (event_id) do update set status='PROCESSING', claimed_at=now() where academic_inbox.institution_id=? and academic_inbox.event_type=? and academic_inbox.payload=cast(? as jsonb) and ((academic_inbox.status='RETRY_PENDING' and academic_inbox.available_at <= now()) or (academic_inbox.status='PROCESSING' and academic_inbox.claimed_at < now()-interval '5 minutes'))").use { statement ->
                    statement.setObject(1, eventId); statement.setObject(2, institutionId); statement.setString(3, eventType); statement.setString(4, payload); statement.setObject(5, institutionId); statement.setString(6, eventType); statement.setString(7, payload)
                    if (statement.executeUpdate() == 1) return true
                }
                connection.prepareStatement("select institution_id,event_type,payload=cast(? as jsonb) from academic_inbox where event_id=?").use { existing ->
                    existing.setString(1, payload); existing.setObject(2, eventId)
                    existing.executeQuery().use { row ->
                        if (!row.next()) throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "inbox record unavailable")
                        if (institutionId != row.getObject(1) || eventType != row.getString(2) || !row.getBoolean(3)) {
                            Metrics.counter("placementportal_academics_inbox_total", "outcome", "conflict").increment()
                            throw AcademicException("ACADEMIC_INBOX_CONFLICT", "event identity was reused with different data")
                        }
                        return false
                    }
                }
            }
        } catch (_: SQLException) {
            throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "inbox is unavailable")
        }
    }

    private fun finish(eventId: UUID, status: String, error: String?) {
        try {
            dataSource.connection.use { connection -> connection.prepareStatement("update academic_inbox set status=?, claimed_at=null, processed_at=case when ?='PROCESSED' then now() else processed_at end, last_error=? where event_id=?").use { statement -> statement.setString(1, status); statement.setString(2, status); statement.setString(3, error); statement.setObject(4, eventId); statement.executeUpdate() } }
        } catch (_: SQLException) { throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "inbox acknowledgement is unavailable") }
    }

    private fun fail(eventId: UUID, error: String) {
        try {
            dataSource.connection.use { connection -> connection.prepareStatement("update academic_inbox set attempts=attempts+1, status=case when attempts+1 >= max_attempts then 'DLQ' else 'RETRY_PENDING' end, available_at=now()+((least(60, power(2, attempts+1))) * interval '1 second'), claimed_at=null, last_error=? where event_id=?").use { statement -> statement.setString(1, error.take(500)); statement.setObject(2, eventId); statement.executeUpdate() } }
        } catch (_: SQLException) { throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "inbox retry state is unavailable") }
    }

    fun interface NotificationSink { fun notify(eventId: UUID, institutionId: UUID, eventType: String, payload: String) }
}
