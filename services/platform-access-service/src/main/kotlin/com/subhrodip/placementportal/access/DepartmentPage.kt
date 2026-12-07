package com.subhrodip.placementportal.access

data class DepartmentPage(
    val items: List<Department>,
    val limit: Int,
    val nextCursor: String?,
    val hasNext: Boolean
) {
    fun items(): List<Department> = items
    fun limit(): Int = limit
    fun nextCursor(): String? = nextCursor
    fun hasNext(): Boolean = hasNext
}
