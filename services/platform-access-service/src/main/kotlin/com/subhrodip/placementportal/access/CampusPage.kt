package com.subhrodip.placementportal.access

data class CampusPage(
    val items: List<Campus>,
    val limit: Int,
    val nextCursor: String?,
    val hasNext: Boolean
) {
    fun items(): List<Campus> = items
    fun limit(): Int = limit
    fun nextCursor(): String? = nextCursor
    fun hasNext(): Boolean = hasNext
}
