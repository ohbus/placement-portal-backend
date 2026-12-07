package com.subhrodip.placementportal.communication

import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.micronaut.data.connection.annotation.Connectable
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.time.Instant
import java.util.UUID

@Singleton
@Connectable
class NoticeService(
    private val repository: NoticeRepository,
    private val audienceResolver: AudienceResolver,
    @Named("mailpit") private val mailpitAdapter: DeliveryAdapter,
    @Named("local-sms") private val smsAdapter: DeliveryAdapter,
    private val metrics: DeliveryMetrics,
) {
    internal constructor(repository: NoticeRepository, audienceResolver: AudienceResolver, mailpitAdapter: DeliveryAdapter, smsAdapter: DeliveryAdapter) : this(repository, audienceResolver, mailpitAdapter, smsAdapter, DeliveryMetrics(PrometheusMeterRegistry(PrometheusConfig.DEFAULT)))

    fun publish(authentication: Authentication?, idempotencyKey: String?, correlationId: String?, reason: String?, mfa: String?, command: NoticeCommand?): NoticeView =
        publish(authentication, idempotencyKey, correlationId, null, reason, mfa, command)

    fun publish(authentication: Authentication?, idempotencyKey: String?, correlationId: String?, traceparent: String?, reason: String?, mfa: String?, command: NoticeCommand?): NoticeView {
        NoticeAuthorization.requireOperator(authentication, command?.institutionId, reason, mfa)
        NoticeValidator.validate(idempotencyKey, correlationId, command); NoticeValidator.validateTraceparent(traceparent)
        val actual = command ?: throw NoticeException(NoticeException.Code.INVALID_REQUEST)
        val prior = repository.findByIdempotency(actual.institutionId!!, idempotencyKey!!)
        val fingerprint = NoticeValidator.fingerprint(actual)
        if (prior.isPresent) { if (fingerprint != prior.get().fingerprint) throw NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT); return view(prior.get()) }
        val resolved = audienceResolver.resolve(actual)
        val resolvedCommand = NoticeCommand(actual.institutionId, actual.templateName, actual.templateVersion, actual.audience, actual.subject, actual.body, resolved)
        NoticeValidator.validate(idempotencyKey, correlationId, resolvedCommand)
        val notice = StoredNotice(UUID.randomUUID(), resolvedCommand.institutionId!!, idempotencyKey, fingerprint, resolvedCommand.templateName!!, resolvedCommand.templateVersion, resolvedCommand.audience!!, resolvedCommand.subject!!, resolvedCommand.body!!, NoticeState.PENDING, UUID.fromString(correlationId), traceparent, authentication!!.name, Instant.now(), resolved.map { StoredRecipient(UUID.randomUUID(), it.subjectReference!!, it.channel!!, it.destination!!, DeliveryState.PENDING, 0, null) })
        try { repository.insert(notice) } catch (exception: NoticeException) {
            if (exception.code != NoticeException.Code.IDEMPOTENCY_CONFLICT) throw exception
            val concurrent = repository.findByIdempotency(notice.institutionId, idempotencyKey).orElseThrow { NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE) }
            if (notice.fingerprint != concurrent.fingerprint) throw exception
            return view(concurrent)
        }
        appendAudit(notice, authentication.name, "NOTICE_PUBLISHED", "SUCCESS", reason!!); metrics.record("published")
        notice.recipients.forEach { deliver(notice, it, authentication.name, reason) }
        return view(repository.findById(notice.institutionId, notice.noticeId).orElseThrow { NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE) })
    }

    fun find(authentication: Authentication?, institutionId: UUID?, noticeId: UUID?, reason: String?, mfa: String?): NoticeView {
        NoticeAuthorization.requireOperator(authentication, institutionId, reason, mfa)
        val notice = repository.findById(institutionId!!, noticeId!!).orElseThrow { NoticeException(NoticeException.Code.NOT_FOUND) }
        appendAudit(notice, authentication!!.name, "NOTICE_VIEWED", "SUCCESS", reason!!); return view(notice)
    }

    fun replay(authentication: Authentication?, institutionId: UUID?, noticeId: UUID?, idempotencyKey: String?, reason: String?, mfa: String?): NoticeView {
        NoticeAuthorization.requireOperator(authentication, institutionId, reason, mfa)
        if (idempotencyKey.isNullOrBlank() || idempotencyKey.length > 128) throw NoticeException(NoticeException.Code.INVALID_REQUEST)
        val notice = repository.findById(institutionId!!, noticeId!!).orElseThrow { NoticeException(NoticeException.Code.NOT_FOUND) }
        if (repository.replayRecorded(institutionId, noticeId, idempotencyKey)) return view(notice)
        try { repository.recordReplay(institutionId, noticeId, idempotencyKey) } catch (exception: NoticeException) { if (exception.code != NoticeException.Code.IDEMPOTENCY_CONFLICT) throw exception; return view(notice) }
        appendAudit(notice, authentication!!.name, "NOTICE_REPLAY_REQUESTED", "SUCCESS", reason!!)
        notice.recipients.filter { it.state != DeliveryState.SENT }.forEach { deliver(notice, it, authentication.name, reason) }
        return view(repository.findById(institutionId, noticeId).orElseThrow { NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE) })
    }

    fun searchAudit(authentication: Authentication?, institutionId: UUID?, correlationId: String?, traceparent: String?, limit: Int, offset: Int, reason: String?, mfa: String?): List<DeliveryAuditView> {
        NoticeAuthorization.requireOperator(authentication, institutionId, reason, mfa)
        if (limit !in 1..100 || offset < 0) throw NoticeException(NoticeException.Code.INVALID_REQUEST)
        val correlation = NoticeValidator.parseCorrelationId(correlationId)
        NoticeValidator.validateTraceparent(traceparent)
        repository.appendChainedAudit(
            institutionId!!, null, authentication!!.name, "NOTICE_AUDIT_SEARCHED", "SUCCESS",
            reason!!, correlation, traceparent, Instant.now(), "NOTICE_AUDIT_SEARCHED|SUCCESS|$correlation"
        )
        metrics.record("audit_search"); return repository.searchAudit(institutionId, limit, offset).map { DeliveryAuditView.from(it) }
    }

    private fun deliver(notice: StoredNotice, recipient: StoredRecipient, actor: String, reason: String) {
        if (recipient.state == DeliveryState.SENT) return
        var attempts = recipient.attempts
        val limit = recipient.attempts + MAX_ATTEMPTS
        val adapter = if (recipient.channel == NoticeChannel.EMAIL) mailpitAdapter else smsAdapter
        while (attempts < limit) { attempts++
            try { val reference = adapter.send(notice.noticeId, RecipientCommand(recipient.subjectReference, recipient.channel, recipient.destination), notice.subject, notice.body); repository.recordAttempt(notice.noticeId, recipient.recipientId, DeliveryState.SENT, attempts, reference); metrics.record("sent"); appendAudit(notice, actor, "DELIVERY_SENT", "SUCCESS", reason); return }
            catch (exception: NoticeException) { if (exception.code != NoticeException.Code.ADAPTER_UNAVAILABLE) throw exception; val state = if (attempts == limit) DeliveryState.DLQ else DeliveryState.FAILED; repository.recordAttempt(notice.noticeId, recipient.recipientId, state, attempts, null); metrics.record("retry"); metrics.record(if (state == DeliveryState.DLQ) "dlq" else "failed"); if (state == DeliveryState.DLQ) { appendAudit(notice, actor, "DELIVERY_DLQ", "FAILED", reason); return } }
        }
    }

    private fun appendAudit(notice: StoredNotice, actor: String, action: String, outcome: String, reason: String) {
        repository.appendChainedAudit(
            notice.institutionId, notice.noticeId, actor, action, outcome, reason,
            notice.correlationId, notice.traceparent, Instant.now(), "${notice.noticeId}|$action|$outcome|$reason"
        )
    }

    private fun view(notice: StoredNotice): NoticeView { val sent = notice.recipients.count { it.state == DeliveryState.SENT }; val failed = notice.recipients.count { it.state == DeliveryState.FAILED }; val dlq = notice.recipients.count { it.state == DeliveryState.DLQ }; val state = if (dlq > 0) NoticeState.DLQ else if (failed > 0) NoticeState.PARTIAL else if (sent == notice.recipients.size) NoticeState.SENT else NoticeState.PENDING; return NoticeView(notice.noticeId, notice.institutionId, notice.templateName, notice.templateVersion, state, notice.recipients.size, sent, failed, dlq, notice.correlationId, notice.createdAt) }
    companion object { const val MAX_ATTEMPTS = 3 }
}
