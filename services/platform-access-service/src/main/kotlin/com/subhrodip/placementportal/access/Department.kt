package com.subhrodip.placementportal.access

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class Department @JsonCreator constructor(
    @param:JsonProperty("departmentId") val departmentId: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("campusId") val campusId: UUID?,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("active") val active: Boolean
) {
    fun departmentId(): UUID = departmentId
    fun institutionId(): UUID = institutionId
    fun campusId(): UUID? = campusId
    fun name(): String = name
    fun active(): Boolean = active
}
