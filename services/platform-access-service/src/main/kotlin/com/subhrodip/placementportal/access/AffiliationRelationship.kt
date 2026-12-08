package com.subhrodip.placementportal.access

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class AffiliationRelationship @JsonCreator constructor(
    @param:JsonProperty("relationshipId") val relationshipId: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("relatedInstitutionId") val relatedInstitutionId: UUID,
    @param:JsonProperty("relationshipType") val relationshipType: String,
    @param:JsonProperty("active") val active: Boolean
) {
    fun relationshipId(): UUID = relationshipId
    fun institutionId(): UUID = institutionId
    fun relatedInstitutionId(): UUID = relatedInstitutionId
    fun relationshipType(): String = relationshipType
    fun active(): Boolean = active
}
