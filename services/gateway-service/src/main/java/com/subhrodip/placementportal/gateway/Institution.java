package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record Institution(UUID institutionId, String name, String type, UUID awardingInstitutionId, boolean active) {
}
