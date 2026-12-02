package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.util.UUID;

@Introspected
public record OfferingCommand(UUID institutionId, UUID termId, UUID courseId, UUID curriculumId,
                              String section, int capacity, String facultySubject) {
    public OfferingCommand(UUID institutionId, UUID termId, UUID courseId, String section, int capacity,
                           String facultySubject) {
        this(institutionId, termId, courseId, null, section, capacity, facultySubject);
    }
}
