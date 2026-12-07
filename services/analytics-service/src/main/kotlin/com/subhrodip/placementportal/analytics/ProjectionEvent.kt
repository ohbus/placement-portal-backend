package com.subhrodip.placementportal.analytics

import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Introspected
@Serdeable
@JvmRecord
data class ProjectionEvent(
    val eventId: UUID?,
    val type: String?,
    val institutionId: UUID?,
    val occurredAt: Instant?,
    val correlationId: UUID?,
    val data: Map<String, Any?>?,
)
