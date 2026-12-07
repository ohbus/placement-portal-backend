package com.subhrodip.placementportal.analytics

import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@Introspected
@Serdeable
@JvmRecord
data class KpiSnapshot(
    val kpiId: String,
    val institutionId: UUID?,
    val value: BigDecimal,
    val lastEventAt: Instant?,
    val freshness: String,
    val lastEventId: UUID?,
    val lagSeconds: Long?,
    val rebuildState: String,
) {
    constructor(kpiId: String, institutionId: UUID?, value: BigDecimal, lastEventAt: Instant?,
                freshness: String, lastEventId: UUID?) :
        this(kpiId, institutionId, value, lastEventAt, freshness, lastEventId, null, "IDLE")
}
