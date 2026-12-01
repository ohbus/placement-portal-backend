package com.subhrodip.placementportal.admissions;

import java.time.Instant;
import java.util.UUID;

public record Enrolment(UUID enrolmentId, UUID applicationId, UUID studentId, UUID linkageId,
                        UUID institutionId, UUID operatingInstitutionId, UUID awardingInstitutionId,
                        String status, Instant enrolledAt) {
}
