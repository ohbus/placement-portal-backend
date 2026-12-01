package com.subhrodip.placementportal.admissions;

import java.util.UUID;

public record EnrolmentCommand(UUID applicationId, UUID institutionId, UUID operatingInstitutionId,
                               UUID awardingInstitutionId) {
}
