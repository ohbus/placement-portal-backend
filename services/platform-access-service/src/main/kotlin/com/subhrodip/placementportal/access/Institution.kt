package com.subhrodip.placementportal.access

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class Institution @JsonCreator constructor(
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("type") val type: String,
    @param:JsonProperty("awardingInstitutionId") val awardingInstitutionId: UUID?,
    @param:JsonProperty("active") val active: Boolean
) {
    fun institutionId(): UUID = institutionId
    fun name(): String = name
    fun type(): String = type
    fun awardingInstitutionId(): UUID? = awardingInstitutionId
    fun active(): Boolean = active
}
