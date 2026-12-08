package com.subhrodip.placementportal.access

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class AuditRecord(
    val auditId: UUID,
    val actorIssuer: String?,
    val actorSubject: String?,
    val action: String?,
    val outcome: String?,
    val targetId: UUID?,
    val scope: String?,
    val institutionId: UUID?,
    val correlationId: UUID?,
    val traceparent: String?,
    val createdAt: Instant
) {
    fun auditId(): UUID = auditId
    fun actorIssuer(): String? = actorIssuer
    fun actorSubject(): String? = actorSubject
    fun action(): String? = action
    fun outcome(): String? = outcome
    fun targetId(): UUID? = targetId
    fun scope(): String? = scope
    fun institutionId(): UUID? = institutionId
    fun correlationId(): UUID? = correlationId
    fun traceparent(): String? = traceparent
    fun createdAt(): Instant = createdAt
}
