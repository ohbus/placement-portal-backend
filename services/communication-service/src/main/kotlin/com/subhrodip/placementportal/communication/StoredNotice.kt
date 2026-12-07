package com.subhrodip.placementportal.communication

import java.time.Instant
import java.util.UUID

data class StoredNotice(
    val noticeId: UUID,
    val institutionId: UUID,
    val idempotencyKey: String,
    val fingerprint: String,
    val templateName: String,
    val templateVersion: Int,
    val audience: String,
    val subject: String,
    val body: String,
    val state: NoticeState,
    val correlationId: UUID,
    val traceparent: String?,
    val actorReference: String,
    val createdAt: Instant,
    val recipients: List<StoredRecipient>
) {
    fun noticeId() = noticeId
    fun institutionId() = institutionId
    fun idempotencyKey() = idempotencyKey
    fun fingerprint() = fingerprint
    fun templateName() = templateName
    fun templateVersion() = templateVersion
    fun audience() = audience
    fun subject() = subject
    fun body() = body
    fun state() = state
    fun correlationId() = correlationId
    fun traceparent() = traceparent
    fun actorReference() = actorReference
    fun createdAt() = createdAt
    fun recipients() = recipients

    constructor(noticeId: UUID, institutionId: UUID, idempotencyKey: String, fingerprint: String,
                templateName: String, templateVersion: Int, audience: String, subject: String, body: String,
                state: NoticeState, correlationId: UUID, actorReference: String, createdAt: Instant,
                recipients: List<StoredRecipient>) : this(
        noticeId, institutionId, idempotencyKey, fingerprint, templateName, templateVersion, audience, subject,
        body, state, correlationId, null, actorReference, createdAt, recipients.toList()
    )
}
