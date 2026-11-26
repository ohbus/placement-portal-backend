package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record Relationship(UUID relationshipId, UUID institutionId, UUID relatedInstitutionId,
                           String relationshipType, boolean active) { }
