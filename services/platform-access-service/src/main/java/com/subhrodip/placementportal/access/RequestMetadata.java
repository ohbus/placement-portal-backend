package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;

import java.util.UUID;

public record RequestMetadata(Authentication authentication, UUID correlationId, UUID causationId,
                             String traceparent, String reason) {
}
