package com.subhrodip.placementportal.access

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import java.util.UUID

data class Campus @JsonCreator constructor(
    @param:JsonProperty("campusId") val campusId: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("active") val active: Boolean
) {
    fun campusId(): UUID = campusId
    fun institutionId(): UUID = institutionId
    fun name(): String = name
    fun active(): Boolean = active
}
