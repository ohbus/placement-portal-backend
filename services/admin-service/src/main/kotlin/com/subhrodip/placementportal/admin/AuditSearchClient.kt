package com.subhrodip.placementportal.admin

import java.util.UUID

fun interface AuditSearchClient {
    fun search(
        bearer: String?,
        reason: String?,
        correlation: String?,
        from: String?,
        to: String?,
        limit: Int,
        scope: String,
        institutionId: UUID?,
        action: String?,
        actor: String?,
        target: UUID?,
        outcome: String?,
        eventCorrelation: UUID?,
        cursor: String?
    ): Map<String, Any?>

    companion object {
        fun empty(): AuditSearchClient = AuditSearchClient { _, _, _, _, _, _, scope, _, _, _, _, _, _, _ ->
            mapOf("scope" to scope, "items" to emptyList<Any>(), "nextCursor" to "")
        }
    }
}
