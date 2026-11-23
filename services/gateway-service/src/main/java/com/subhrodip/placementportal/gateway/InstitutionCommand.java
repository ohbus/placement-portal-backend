package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record InstitutionCommand(String name, String type, UUID awardingInstitutionId,
                                 String reason, String mfaAssurance) {
}
