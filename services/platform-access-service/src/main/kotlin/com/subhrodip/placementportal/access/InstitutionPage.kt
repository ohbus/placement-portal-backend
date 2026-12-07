package com.subhrodip.placementportal.access

data class InstitutionPage(
    val items: List<Institution>,
    val limit: Int,
    val nextCursor: String?,
    val hasNext: Boolean
) {
    fun items(): List<Institution> = items
    fun limit(): Int = limit
    fun nextCursor(): String? = nextCursor
    fun hasNext(): Boolean = hasNext
}
