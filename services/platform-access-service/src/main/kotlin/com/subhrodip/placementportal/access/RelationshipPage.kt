package com.subhrodip.placementportal.access

import io.micronaut.serde.annotation.Serdeable

@Serdeable
data class RelationshipPage(
    val items: List<AffiliationRelationship>,
    val limit: Int,
    val nextCursor: String?,
    val hasNext: Boolean
) {
    fun items(): List<AffiliationRelationship> = items
    fun limit(): Int = limit
    fun nextCursor(): String? = nextCursor
    fun hasNext(): Boolean = hasNext
}
