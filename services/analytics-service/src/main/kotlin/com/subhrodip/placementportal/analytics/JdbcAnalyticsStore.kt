package com.subhrodip.placementportal.analytics

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.data.connection.annotation.Connectable
import jakarta.inject.Singleton
import java.math.BigDecimal
import java.sql.Connection
import java.sql.SQLException
import java.sql.Statement
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import kotlin.math.max

@Singleton
@Connectable
open class JdbcAnalyticsStore(private val dataSource: DataSource) : AnalyticsStore {
    override fun accept(
        event: ProjectionEvent,
        kpiId: String?,
        delta: BigDecimal?,
        noop: Boolean,
        scope: AnalyticsScope?,
    ): String {
        val institutionId = event.institutionId!!
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    lockInstitution(connection, institutionId)
                    if (!insertClaim(connection, event)) {
                        connection.commit()
                        return "DUPLICATE"
                    }
                    val outcome = when {
                        delta == null && noop -> {
                            markProcessed(connection, event)
                            "ACKNOWLEDGED"
                        }
                        delta == null -> {
                            markProcessed(connection, event)
                            insertDlq(connection, event, institutionId, "UNKNOWN_EVENT_TYPE")
                            if (scope != null) {
                                insertOperationAudit(connection, "INGEST", institutionId, event, scope, "QUARANTINED")
                            }
                            "QUARANTINED"
                        }
                        else -> {
                            upsertKpi(connection, institutionId, kpiId!!, delta, event)
                            markProcessed(connection, event)
                            "APPLIED"
                        }
                    }
                    connection.commit()
                    return outcome
                } catch (exception: SQLException) {
                    connection.rollback()
                    throw exception
                } catch (exception: RuntimeException) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException(
                if (delta == null && !noop && scope != null) {
                    "analytics quarantine unavailable"
                } else {
                    "analytics storage unavailable"
                },
            )
        }
    }

    override fun claim(event: ProjectionEvent): Boolean {
        try {
            dataSource.connection.use { connection ->
                return insertClaim(connection, event)
            }
        } catch (exception: SQLException) {
            throw AnalyticsException("analytics storage unavailable")
        }
    }

    override fun claimReplay(event: ProjectionEvent): Boolean {
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "update analytics_events set event_type = ?, occurred_at = ?, correlation_id = ?, " +
                        "payload = cast(? as jsonb), processed = false where event_id = ? " +
                        "and institution_id = ? and exists (select 1 from analytics_dlq where event_id = ?)",
                ).use { statement ->
                    connection.autoCommit = false
                    try {
                        statement.setString(1, event.type)
                        statement.setTimestamp(2, Timestamp.from(event.occurredAt))
                        statement.setObject(3, event.correlationId)
                        statement.setString(4, JsonSupport.write(event.data))
                        statement.setObject(5, event.eventId)
                        statement.setObject(6, event.institutionId)
                        statement.setObject(7, event.eventId)
                        val claimed = statement.executeUpdate() == 1
                        connection.commit()
                        return claimed
                    } catch (exception: SQLException) {
                        connection.rollback()
                        throw exception
                    }
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException("analytics storage unavailable")
        }
    }

    override fun apply(institutionId: UUID, kpiId: String, delta: BigDecimal, event: ProjectionEvent) =
        applyInternal(institutionId, kpiId, delta, event, null)

    override fun applyAndAudit(
        institutionId: UUID,
        kpiId: String,
        delta: BigDecimal,
        event: ProjectionEvent,
        scope: AnalyticsScope,
    ) = applyInternal(institutionId, kpiId, delta, event, scope)

    private fun applyInternal(
        institutionId: UUID,
        kpiId: String,
        delta: BigDecimal,
        event: ProjectionEvent,
        scope: AnalyticsScope?,
    ) {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    lockInstitution(connection, institutionId)
                    upsertKpi(connection, institutionId, kpiId, delta, event)
                    markProcessed(connection, event)
                    if (scope != null) {
                        insertOperationAudit(connection, "REPLAY", institutionId, event, scope, "APPLIED")
                    }
                    connection.commit()
                } catch (exception: SQLException) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException("analytics storage unavailable")
        }
    }

    override fun read(institutionId: UUID, kpiId: String, now: Instant): KpiSnapshot {
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select k.value, k.last_event_at, k.last_event_id, s.rebuild_state " +
                        "from (select cast(? as uuid) institution_id) i " +
                        "left join analytics_kpis k on k.institution_id = i.institution_id and k.kpi_id = ? " +
                        "left join analytics_projection_state s on s.institution_id = i.institution_id",
                ).use { statement ->
                    statement.setObject(1, institutionId)
                    statement.setString(2, kpiId)
                    statement.executeQuery().use { result ->
                        if (!result.next()) {
                            return KpiSnapshot(
                                kpiId,
                                institutionId,
                                BigDecimal.ZERO,
                                null,
                                AnalyticsProjectionService.freshness(null, now),
                                null,
                            )
                        }
                        val timestamp = result.getTimestamp("last_event_at")
                        val lastEventAt = timestamp?.toInstant()
                        val value = result.getBigDecimal("value")
                        val rebuildState = result.getString("rebuild_state")
                        return KpiSnapshot(
                            kpiId,
                            institutionId,
                            value ?: BigDecimal.ZERO,
                            lastEventAt,
                            AnalyticsProjectionService.freshness(lastEventAt, now),
                            result.getObject("last_event_id") as UUID?,
                            lastEventAt?.let { max(0L, Duration.between(it, now).seconds) },
                            rebuildState ?: "IDLE",
                        )
                    }
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException("analytics storage unavailable")
        }
    }

    override fun quarantine(event: ProjectionEvent, reason: String) =
        quarantineInternal(event, reason, null, "INGEST")

    override fun quarantineAndAudit(
        event: ProjectionEvent,
        reason: String,
        scope: AnalyticsScope?,
        operation: String,
    ) = quarantineInternal(event, reason, scope, operation)

    private fun quarantineInternal(
        event: ProjectionEvent,
        reason: String,
        scope: AnalyticsScope?,
        operation: String,
    ) {
        val institutionId = event.institutionId!!
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    lockInstitution(connection, institutionId)
                    markProcessed(connection, event)
                    insertDlq(connection, event, institutionId, reason)
                    if (scope != null) {
                        insertOperationAudit(connection, operation, institutionId, event, scope, "QUARANTINED")
                    }
                    connection.commit()
                } catch (exception: SQLException) {
                    connection.rollback()
                    throw exception
                } catch (exception: RuntimeException) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException(if (scope != null) "analytics quarantine unavailable" else "analytics storage unavailable")
        }
    }

    override fun acknowledge(event: ProjectionEvent) = acknowledgeInternal(event, null)

    override fun acknowledgeAndAudit(event: ProjectionEvent, scope: AnalyticsScope) = acknowledgeInternal(event, scope)

    private fun acknowledgeInternal(event: ProjectionEvent, scope: AnalyticsScope?) {
        val institutionId = event.institutionId!!
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    lockInstitution(connection, institutionId)
                    markProcessed(connection, event)
                    if (scope != null) {
                        insertOperationAudit(connection, "REPLAY", institutionId, event, scope, "ACKNOWLEDGED")
                    }
                    connection.commit()
                } catch (exception: SQLException) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException("analytics storage unavailable")
        }
    }

    override fun rebuild(institutionId: UUID, effects: List<AnalyticsStore.ProjectionEffect>) {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    lockInstitution(connection, institutionId)
                    val supplied = effects.map { it.event.eventId }.toSet()
                    connection.prepareStatement(
                        "select event_id from analytics_events e where institution_id = ? and processed = true " +
                            "and not exists (select 1 from analytics_dlq d where d.event_id = e.event_id)",
                    ).use { history ->
                        history.setObject(1, institutionId)
                        history.executeQuery().use { events ->
                            while (events.next()) {
                                if (events.getObject("event_id") as UUID !in supplied) {
                                    throw SQLException("rebuild history is incomplete")
                                }
                            }
                        }
                    }
                    connection.prepareStatement("delete from analytics_kpis where institution_id = ?").use { delete ->
                        delete.setObject(1, institutionId)
                        delete.executeUpdate()
                    }
                    if (effects.isNotEmpty()) {
                        val totals = linkedMapOf<String, KpiAggregate>()
                        connection.prepareStatement(
                            "insert into analytics_events(event_id, institution_id, event_type, occurred_at, correlation_id, payload, processed) " +
                                "values (?, ?, ?, ?, ?, cast(? as jsonb), true) on conflict (event_id) do update " +
                                "set processed = true where analytics_events.institution_id = excluded.institution_id " +
                                "and analytics_events.event_type = excluded.event_type " +
                                "and analytics_events.occurred_at = excluded.occurred_at " +
                                "and analytics_events.correlation_id = excluded.correlation_id " +
                                "and analytics_events.payload = excluded.payload",
                        ).use { canonical ->
                            for (effect in effects) {
                                val event = effect.event
                                canonical.setObject(1, event.eventId)
                                canonical.setObject(2, institutionId)
                                canonical.setString(3, event.type)
                                canonical.setTimestamp(4, Timestamp.from(event.occurredAt))
                                canonical.setObject(5, event.correlationId)
                                canonical.setString(6, JsonSupport.write(event.data))
                                canonical.addBatch()
                                if (effect.kpiId != null) {
                                    val occurredAt = event.occurredAt!!
                                    val eventId = event.eventId!!
                                    val delta = effect.value!!
                                    val existing = totals[effect.kpiId]
                                    if (existing == null) {
                                        totals[effect.kpiId] = KpiAggregate(delta, occurredAt, eventId)
                                    } else {
                                        existing.value = existing.value.add(delta)
                                        if (occurredAt >= existing.lastEventAt) {
                                            existing.lastEventAt = occurredAt
                                            existing.lastEventId = eventId
                                        }
                                    }
                                }
                            }
                            for (count in canonical.executeBatch()) {
                                if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                                    throw SQLException("rebuild event conflicts with canonical history")
                                }
                            }
                        }
                        connection.prepareStatement("delete from analytics_dlq where event_id = ?").use { deleteDlq ->
                            for (effect in effects) {
                                deleteDlq.setObject(1, effect.event.eventId)
                                deleteDlq.addBatch()
                            }
                            deleteDlq.executeBatch()
                        }
                        if (totals.isNotEmpty()) {
                            connection.prepareStatement(
                                "insert into analytics_kpis(institution_id, kpi_id, value, last_event_at, freshness, last_event_id) " +
                                    "values (?, ?, ?, ?, 'FRESH', ?)",
                            ).use { aggregate ->
                                for ((kpiId, total) in totals) {
                                    aggregate.setObject(1, institutionId)
                                    aggregate.setString(2, kpiId)
                                    aggregate.setBigDecimal(3, total.value)
                                    aggregate.setTimestamp(4, Timestamp.from(total.lastEventAt))
                                    aggregate.setObject(5, total.lastEventId)
                                    aggregate.addBatch()
                                }
                                aggregate.executeBatch()
                            }
                        }
                    }
                    connection.commit()
                } catch (exception: SQLException) {
                    connection.rollback()
                    throw exception
                } catch (exception: RuntimeException) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException("analytics rebuild unavailable")
        }
    }

    override fun operation(
        operation: String,
        institutionId: UUID?,
        event: ProjectionEvent?,
        scope: AnalyticsScope,
        outcome: String,
    ) {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    insertOperationAudit(connection, operation, institutionId, event, scope, outcome)
                    if ("REBUILD" == operation) {
                        val active = if ("RUNNING" == outcome) 1 else 0
                        connection.prepareStatement(
                            "insert into analytics_projection_state(institution_id, rebuild_state, updated_at, active_rebuilds) " +
                                "values (?, ?, now(), ?) on conflict (institution_id) do update set " +
                                "active_rebuilds = excluded.active_rebuilds, " +
                                "rebuild_state = excluded.rebuild_state, updated_at = now()",
                        ).use { state ->
                            state.setObject(1, institutionId)
                            state.setString(2, outcome)
                            state.setInt(3, active)
                            state.executeUpdate()
                        }
                    }
                    connection.commit()
                } catch (exception: SQLException) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AnalyticsException("analytics audit unavailable")
        }
    }

    private data class KpiAggregate(var value: BigDecimal, var lastEventAt: Instant, var lastEventId: UUID)

    private object JsonSupport {
        private val MAPPER = ObjectMapper()

        fun write(value: Any?): String =
            try {
                MAPPER.writeValueAsString(value)
            } catch (exception: JsonProcessingException) {
                throw AnalyticsException("invalid event payload")
            }
    }

    companion object {
        private fun insertOperationAudit(
            connection: Connection,
            operation: String,
            institutionId: UUID?,
            event: ProjectionEvent?,
            scope: AnalyticsScope,
            outcome: String,
        ) {
            connection.prepareStatement(
                "insert into analytics_operation_audit(audit_id, operation, institution_id, event_id, " +
                    "correlation_id, issuer, subject, reason, outcome) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).use { audit ->
                audit.setObject(1, UUID.randomUUID())
                audit.setString(2, operation)
                audit.setObject(3, institutionId)
                audit.setObject(4, event?.eventId)
                audit.setObject(5, event?.correlationId)
                audit.setString(6, scope.issuer)
                audit.setString(7, scope.subject)
                audit.setString(8, scope.reason ?: "")
                audit.setString(9, outcome)
                audit.executeUpdate()
            }
        }

        private fun insertClaim(connection: Connection, event: ProjectionEvent): Boolean {
            connection.prepareStatement(
                "insert into analytics_events(event_id, institution_id, event_type, occurred_at, correlation_id, payload, processed) " +
                    "values (?, ?, ?, ?, ?, cast(? as jsonb), false) on conflict (event_id) do nothing",
            ).use { statement ->
                statement.setObject(1, event.eventId)
                statement.setObject(2, event.institutionId)
                statement.setString(3, event.type)
                statement.setTimestamp(4, Timestamp.from(event.occurredAt))
                statement.setObject(5, event.correlationId)
                statement.setString(6, JsonSupport.write(event.data))
                return statement.executeUpdate() == 1
            }
        }

        private fun upsertKpi(
            connection: Connection,
            institutionId: UUID,
            kpiId: String,
            delta: BigDecimal,
            event: ProjectionEvent,
        ) {
            connection.prepareStatement(
                "insert into analytics_kpis(institution_id, kpi_id, value, last_event_at, freshness, last_event_id) " +
                    "values (?, ?, ?, ?, 'FRESH', ?) on conflict (institution_id, kpi_id) do update set " +
                    "value = analytics_kpis.value + excluded.value, last_event_at = greatest(analytics_kpis.last_event_at, excluded.last_event_at), " +
                    "freshness = 'FRESH', last_event_id = case when excluded.last_event_at >= analytics_kpis.last_event_at " +
                    "then excluded.last_event_id else analytics_kpis.last_event_id end",
            ).use { statement ->
                statement.setObject(1, institutionId)
                statement.setString(2, kpiId)
                statement.setBigDecimal(3, delta)
                statement.setTimestamp(4, Timestamp.from(event.occurredAt))
                statement.setObject(5, event.eventId)
                statement.executeUpdate()
            }
        }

        private fun insertDlq(
            connection: Connection,
            event: ProjectionEvent,
            institutionId: UUID,
            reason: String,
        ) {
            connection.prepareStatement(
                "insert into analytics_dlq(event_id, institution_id, payload, reason, created_at) " +
                    "values (?, ?, cast(? as jsonb), ?, now())",
            ).use { statement ->
                statement.setObject(1, event.eventId)
                statement.setObject(2, institutionId)
                statement.setString(3, JsonSupport.write(event.data))
                statement.setString(4, reason)
                statement.executeUpdate()
            }
        }

        private fun lockInstitution(connection: Connection, institutionId: UUID) {
            connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?, 0))").use { lock ->
                lock.setString(1, institutionId.toString())
                lock.executeQuery().close()
            }
        }

        private fun markProcessed(connection: Connection, event: ProjectionEvent) {
            connection.prepareStatement(
                "update analytics_events set processed = true where event_id = ? and processed = false " +
                    "and institution_id = ? and event_type = ? and occurred_at = ? " +
                    "and correlation_id = ? and payload = cast(? as jsonb)",
            ).use { processed ->
                processed.setObject(1, event.eventId)
                processed.setObject(2, event.institutionId)
                processed.setString(3, event.type)
                processed.setTimestamp(4, Timestamp.from(event.occurredAt))
                processed.setObject(5, event.correlationId)
                processed.setString(6, JsonSupport.write(event.data))
                if (processed.executeUpdate() != 1) {
                    throw SQLException("analytics event claim expired")
                }
            }
            connection.prepareStatement("delete from analytics_dlq where event_id = ?").use { delete ->
                delete.setObject(1, event.eventId)
                delete.executeUpdate()
            }
        }
    }
}
