package com.subhrodip.placementportal.gateway

import java.time.Instant
import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class AuditRecord(val auditId: UUID, val actorIssuer: String, val actorSubject: String, val action: String, val outcome: String, val targetId: UUID?, val scope: String, val institutionId: UUID?, val correlationId: UUID, val traceparent: String, val createdAt: Instant)
