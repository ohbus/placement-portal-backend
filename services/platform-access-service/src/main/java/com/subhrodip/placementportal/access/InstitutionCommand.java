package com.subhrodip.placementportal.access;

import java.util.UUID;

public record InstitutionCommand(String name, String type, UUID awardingInstitutionId,
                                 String reason, String mfaAssurance) {
}
