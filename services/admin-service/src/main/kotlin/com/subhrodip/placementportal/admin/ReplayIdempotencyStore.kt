package com.subhrodip.placementportal.admin

import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

@Singleton
class ReplayIdempotencyStore(private val dataSource: DataSource) {
    fun claim(issuer: String?, subject: String?, scope: String?, institutionId: UUID?, idempotencyKey: String?, dlqRecordId: UUID, correlationId: UUID, reason: String?, traceparent: String?): ReplayResult {
        val commandId = UUID.randomUUID()
        dataSource.connection.use { connection ->
            val inserted = connection.prepareStatement("""
                insert into replay_commands(scope, idempotency_key, institution_id, actor_issuer,
                    actor_subject, dlq_record_id, command_id, correlation_id, reason, traceparent)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                on conflict on constraint replay_command_namespace do nothing
            """).use { insert ->
                insert.queryTimeout = 5
                insert.setString(1, scope); insert.setString(2, idempotencyKey); insert.setObject(3, institutionId)
                insert.setString(4, issuer); insert.setString(5, subject); insert.setObject(6, dlqRecordId)
                insert.setObject(7, commandId); insert.setObject(8, correlationId); insert.setString(9, reason); insert.setString(10, traceparent)
                insert.executeUpdate()
            }
            return if (inserted == 1) ReplayResult("ACCEPTED", commandId, correlationId)
            else existing(connection, issuer, subject, scope, institutionId, idempotencyKey, dlqRecordId)
        }
    }

    private fun existing(connection: Connection, issuer: String?, subject: String?, scope: String?, institutionId: UUID?, idempotencyKey: String?, dlqRecordId: UUID): ReplayResult =
        connection.prepareStatement("""
            select command_id, correlation_id,
                   actor_issuer = ? and actor_subject = ? and dlq_record_id = ? as equivalent
            from replay_commands
            where scope = ? and idempotency_key = ? and institution_id is not distinct from ?
        """).use { select ->
            select.queryTimeout = 5
            select.setString(1, issuer); select.setString(2, subject); select.setObject(3, dlqRecordId)
            select.setString(4, scope); select.setString(5, idempotencyKey); select.setObject(6, institutionId)
            select.executeQuery().use { rows ->
                if (!rows.next()) throw SQLException("Replay command acknowledgement unavailable")
                if (rows.getBoolean("equivalent")) ReplayResult("DUPLICATE", rows.getObject("command_id", UUID::class.java), rows.getObject("correlation_id", UUID::class.java))
                else ReplayResult("CONFLICT", null, null)
            }
        }

    data class ReplayResult(val status: String, val commandId: UUID?, val correlationId: UUID?)
}
