package com.subhrodip.placementportal.audit

import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import javax.sql.DataSource

@Singleton
class AuditRetentionService(private val dataSource: DataSource) {
    private val clock: Clock = Clock.systemUTC()

    internal constructor(dataSource: DataSource, clock: Clock) : this(dataSource) { this.clockOverride = clock }
    private var clockOverride: Clock? = null
    private val nowClock get() = clockOverride ?: clock

    fun evaluate(institutionId: UUID?, cutoff: Instant?, limit: Int): Int {
        require(institutionId != null && cutoff != null && limit in 1..1000) { "bounded retention evaluation is required" }
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            try {
                var decisions = 0
                connection.prepareStatement("""
                    select e.event_id, h.hold_id from audit_events e
                    left join privacy_holds h on h.institution_id = e.institution_id
                      and h.subject_ref = e.target_id::text and h.status = 'ACTIVE'
                    where e.institution_id = ? and e.occurred_at <= ?
                      and not exists (select 1 from audit_retention_decisions d where d.event_id = e.event_id)
                    order by e.occurred_at, e.event_id limit ?
                """).use { candidates ->
                    candidates.setObject(1, institutionId); candidates.setTimestamp(2, Timestamp.from(cutoff)); candidates.setInt(3, limit)
                    candidates.executeQuery().use { rows ->
                        connection.prepareStatement("""
                            insert into audit_retention_decisions(decision_id, event_id, institution_id, hold_id,
                              decision, reason_hash, evaluated_at) values (?, ?, ?, ?, ?, ?, ?)
                            on conflict (event_id, decision) do nothing
                        """).use { insert ->
                            var batched = 0
                            while (rows.next()) {
                                val eventId = rows.getObject("event_id", UUID::class.java)
                                val holdId = rows.getObject("hold_id", UUID::class.java)
                                val decision = if (holdId == null) APPEND_ONLY_DECISION else HOLD_DECISION
                                insert.setObject(1, UUID.randomUUID())
                                insert.setObject(2, eventId)
                                insert.setObject(3, institutionId)
                                insert.setObject(4, holdId)
                                insert.setString(5, decision)
                                insert.setString(6, digest(if (holdId == null) "append-only audit evidence" else HOLD_REASON))
                                insert.setTimestamp(7, Timestamp.from(nowClock.instant()))
                                insert.addBatch()
                                batched++
                            }
                            if (batched > 0) {
                                decisions = insert.executeBatch().sum()
                            }
                        }
                    }
                }
                connection.commit(); return decisions
            } catch (failure: RuntimeException) {
                connection.rollback()
                throw failure
            } catch (failure: SQLException) {
                connection.rollback()
                throw failure
            }
        }
    }

    @Scheduled(fixedDelay = "${'$'}{placementportal.audit.retention.poll-interval:1h}")
    fun scheduledSweep() {
        val cutoff = nowClock.instant().minus(Duration.ofDays(180))
        val institutionIds = mutableListOf<UUID>()
        dataSource.connection.use { connection ->
            connection.prepareStatement("select distinct institution_id from audit_events").use { statement ->
                statement.executeQuery().use { rows ->
                    while (rows.next()) {
                        institutionIds.add(rows.getObject(1, UUID::class.java))
                    }
                }
            }
        }
        for (institutionId in institutionIds) {
            while (evaluate(institutionId, cutoff, 1000) > 0) {
                // Drain all unevaluated batches for this institution.
            }
        }
    }

    private fun digest(value: String) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)))

    private companion object {
        const val HOLD_DECISION = "RETAIN_HELD"
        const val APPEND_ONLY_DECISION = "RETAIN_APPEND_ONLY"
        const val HOLD_REASON = "active legal or operational hold"
    }
}
