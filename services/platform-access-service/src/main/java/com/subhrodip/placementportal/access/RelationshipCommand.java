package com.subhrodip.placementportal.access;

import java.util.UUID;

public record RelationshipCommand(UUID institutionId, UUID relatedInstitutionId, String relationshipType,
                                  boolean active, String reason, String mfaAssurance) {
}
