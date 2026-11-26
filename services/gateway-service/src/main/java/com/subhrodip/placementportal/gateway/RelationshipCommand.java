package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record RelationshipCommand(UUID institutionId, UUID relatedInstitutionId, String relationshipType,
                                  boolean active, String reason, String mfaAssurance) { }
