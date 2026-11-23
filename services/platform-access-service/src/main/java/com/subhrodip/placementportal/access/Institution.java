package com.subhrodip.placementportal.access;

import java.util.UUID;

public record Institution(UUID institutionId, String name, String type, UUID awardingInstitutionId, boolean active) {
}
