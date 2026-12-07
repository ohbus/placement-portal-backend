package com.subhrodip.placementportal.communication

import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.HexFormat
import java.util.Optional
import java.util.UUID
import javax.sql.DataSource

@Singleton
class JdbcNoticeRepository(private val dataSource: DataSource) : NoticeRepository {
    override fun findByIdempotency(institutionId: UUID, idempotencyKey: String) = find("select * from notices where institution_id = ? and idempotency_key = ?", institutionId, idempotencyKey)
    override fun findById(institutionId: UUID, noticeId: UUID) = find("select * from notices where institution_id = ? and notice_id = ?", institutionId, noticeId)
    override fun replayRecorded(institutionId: UUID, noticeId: UUID, idempotencyKey: String): Boolean = try { dataSource.connection.use { c -> c.prepareStatement("select 1 from notice_replays where institution_id = ? and notice_id = ? and idempotency_key = ?").use { s -> s.setObject(1, institutionId); s.setObject(2, noticeId); s.setString(3, idempotencyKey); s.executeQuery().use { it.next() } } } } catch (e: SQLException) { throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) }
    override fun recordReplay(institutionId: UUID, noticeId: UUID, idempotencyKey: String) { try { dataSource.connection.use { c -> c.prepareStatement("insert into notice_replays(institution_id, notice_id, idempotency_key) values (?, ?, ?)").use { s -> s.setObject(1, institutionId); s.setObject(2, noticeId); s.setString(3, idempotencyKey); s.executeUpdate() } } } catch (e: SQLException) { if (e.sqlState == "23505") throw NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT, e); throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) } }
    override fun insert(notice: StoredNotice) { try { dataSource.connection.use { c -> c.autoCommit = false; try { c.prepareStatement("insert into notices(notice_id, institution_id, idempotency_key, fingerprint, template_name, template_version, audience, subject, body, state, correlation_id, traceparent, actor_reference, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)").use { s -> s.setObject(1, notice.noticeId); s.setObject(2, notice.institutionId); s.setString(3, notice.idempotencyKey); s.setString(4, notice.fingerprint); s.setString(5, notice.templateName); s.setInt(6, notice.templateVersion); s.setString(7, notice.audience); s.setString(8, notice.subject); s.setString(9, notice.body); s.setString(10, notice.state.name); s.setObject(11, notice.correlationId); s.setString(12, notice.traceparent); s.setString(13, notice.actorReference); s.setTimestamp(14, Timestamp.from(notice.createdAt)); s.executeUpdate() }; c.prepareStatement("insert into notice_recipients(recipient_id, notice_id, institution_id, subject_reference, channel, destination, state, attempts) values (?, ?, ?, ?, ?, ?, ?, ?)").use { s -> notice.recipients.forEach { r -> s.setObject(1, r.recipientId); s.setObject(2, notice.noticeId); s.setObject(3, notice.institutionId); s.setString(4, r.subjectReference); s.setString(5, r.channel.name); s.setString(6, r.destination); s.setString(7, r.state.name); s.setInt(8, r.attempts); s.addBatch() }; s.executeBatch() }; c.commit() } catch (e: SQLException) { rollback(c); if (e.sqlState == "23505") throw NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT, e); throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) } } } catch (e: SQLException) { throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) } }
    override fun recordAttempt(noticeId: UUID, recipientId: UUID, state: DeliveryState, attempts: Int, externalReference: String?) { try { dataSource.connection.use { c -> c.autoCommit = false; try { c.prepareStatement("insert into delivery_attempts(attempt_id, notice_id, recipient_id, attempt_number, state, external_reference, created_at) values (?, ?, ?, ?, ?, ?, now())").use { s -> s.setObject(1, UUID.randomUUID()); s.setObject(2, noticeId); s.setObject(3, recipientId); s.setInt(4, attempts); s.setString(5, state.name); s.setString(6, externalReference); s.executeUpdate() }; c.prepareStatement("update notice_recipients set state = ?, attempts = ?, external_reference = ? where notice_id = ? and recipient_id = ?").use { s -> s.setString(1, state.name); s.setInt(2, attempts); s.setString(3, externalReference); s.setObject(4, noticeId); s.setObject(5, recipientId); s.executeUpdate() }; updateNoticeState(c, noticeId); c.commit() } catch (e: SQLException) { rollback(c); throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) } } } catch (e: SQLException) { throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) } }
    override fun appendAudit(entry: AuditEntry) { try { dataSource.connection.use { c -> insertAudit(c, entry) } } catch (e: SQLException) { throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) } }
    override fun latestIntegrityHash(institutionId: UUID): String = try { dataSource.connection.use { c -> latestIntegrityHash(c, institutionId) } } catch (e: SQLException) { throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) }
    override fun appendChainedAudit(
        institutionId: UUID,
        noticeId: UUID?,
        actorReference: String,
        action: String,
        outcome: String,
        reason: String,
        correlationId: UUID,
        traceparent: String?,
        occurredAt: Instant,
        digestPayload: String
    ) {
        try {
            dataSource.connection.use { c ->
                c.autoCommit = false
                try {
                    c.prepareStatement("select pg_advisory_xact_lock(hashtext(?))").use { s ->
                        s.setString(1, institutionId.toString())
                        s.executeQuery().close()
                    }
                    val previous = latestIntegrityHash(c, institutionId)
                    val integrityHash = HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest("$previous|$digestPayload".toByteArray(StandardCharsets.UTF_8))
                    )
                    insertAudit(
                        c,
                        AuditEntry(
                            UUID.randomUUID(), institutionId, noticeId, actorReference, action, outcome,
                            reason, correlationId, traceparent, occurredAt, previous, integrityHash
                        )
                    )
                    c.commit()
                } catch (e: SQLException) {
                    rollback(c)
                    throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e)
                }
            }
        } catch (e: SQLException) {
            throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e)
        }
    }
    override fun searchAudit(institutionId: UUID, limit: Int, offset: Int): List<AuditEntry> = try { dataSource.connection.use { c -> c.prepareStatement("select event_id, notice_id, institution_id, actor_reference, action, outcome, reason, correlation_id, traceparent, occurred_at, previous_integrity_hash, integrity_hash from notice_audit where institution_id = ? order by occurred_at desc, event_id desc limit ? offset ?").use { s -> s.setObject(1, institutionId); s.setInt(2, limit); s.setInt(3, offset); s.executeQuery().use { r -> buildList { while (r.next()) add(AuditEntry(r.getObject("event_id", UUID::class.java), r.getObject("institution_id", UUID::class.java), r.getObject("notice_id", UUID::class.java), r.getString("actor_reference"), r.getString("action"), r.getString("outcome"), r.getString("reason"), r.getObject("correlation_id", UUID::class.java), r.getString("traceparent"), r.getTimestamp("occurred_at").toInstant(), r.getString("previous_integrity_hash"), r.getString("integrity_hash"))) } } } } } catch (e: SQLException) { throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) }
    private fun latestIntegrityHash(c: Connection, institutionId: UUID): String = c.prepareStatement("select integrity_hash from notice_audit where institution_id = ? order by occurred_at desc, event_id desc limit 1").use { s -> s.setObject(1, institutionId); s.executeQuery().use { r -> if (r.next()) r.getString(1) else "" } }
    private fun insertAudit(c: Connection, entry: AuditEntry) { c.prepareStatement("insert into notice_audit(event_id, notice_id, institution_id, actor_reference, action, outcome, reason, correlation_id, traceparent, occurred_at, previous_integrity_hash, integrity_hash) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)").use { s -> s.setObject(1, entry.eventId); s.setObject(2, entry.noticeId); s.setObject(3, entry.institutionId); s.setString(4, entry.actorReference); s.setString(5, entry.action); s.setString(6, entry.outcome); s.setString(7, entry.reason); s.setObject(8, entry.correlationId); s.setString(9, entry.traceparent); s.setTimestamp(10, Timestamp.from(entry.occurredAt)); s.setString(11, entry.previousIntegrityHash); s.setString(12, entry.integrityHash); s.executeUpdate() } }
    private fun find(sql: String, institutionId: UUID, value: Any): Optional<StoredNotice> = try { dataSource.connection.use { c -> c.prepareStatement(sql).use { s -> s.setObject(1, institutionId); s.setObject(2, value); s.executeQuery().use { r -> if (r.next()) Optional.of(readNotice(c, r)) else Optional.empty() } } } } catch (e: SQLException) { throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, e) }
    private fun readNotice(c: Connection, r: ResultSet): StoredNotice { val id = r.getObject("notice_id", UUID::class.java); val recipients = c.prepareStatement("select recipient_id, subject_reference, channel, destination, state, attempts, external_reference from notice_recipients where notice_id = ? order by recipient_id").use { s -> s.setObject(1, id); s.executeQuery().use { rows -> buildList { while (rows.next()) add(StoredRecipient(rows.getObject("recipient_id", UUID::class.java), rows.getString("subject_reference"), NoticeChannel.valueOf(rows.getString("channel")), rows.getString("destination"), DeliveryState.valueOf(rows.getString("state")), rows.getInt("attempts"), rows.getString("external_reference"))) } } }; return StoredNotice(id, r.getObject("institution_id", UUID::class.java), r.getString("idempotency_key"), r.getString("fingerprint"), r.getString("template_name"), r.getInt("template_version"), r.getString("audience"), r.getString("subject"), r.getString("body"), NoticeState.valueOf(r.getString("state")), r.getObject("correlation_id", UUID::class.java), r.getString("traceparent"), r.getString("actor_reference"), r.getTimestamp("created_at").toInstant(), recipients) }
    private fun updateNoticeState(c: Connection, id: UUID) { c.prepareStatement("update notices set state = case when exists (select 1 from notice_recipients where notice_id = ? and state = 'DLQ') then 'DLQ' when exists (select 1 from notice_recipients where notice_id = ? and state = 'FAILED') then 'PARTIAL' when not exists (select 1 from notice_recipients where notice_id = ? and state <> 'SENT') then 'SENT' else 'PENDING' end where notice_id = ?").use { s -> repeat(4) { s.setObject(it + 1, id) }; s.executeUpdate() } }
    private fun rollback(c: Connection) { try { c.rollback() } catch (_: SQLException) { } }
}
