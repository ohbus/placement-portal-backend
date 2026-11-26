package com.subhrodip.placementportal.access;

import java.util.UUID;

public record AffiliationRelationship(UUID relationshipId, UUID institutionId, UUID relatedInstitutionId,
                                     String relationshipType, boolean active) {
}
