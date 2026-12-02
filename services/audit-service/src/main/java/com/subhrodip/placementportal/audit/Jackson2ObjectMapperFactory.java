package com.subhrodip.placementportal.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.annotation.Factory;
import jakarta.inject.Singleton;

/** Supplies the mapper required by the Kafka audit consumer at runtime. */
@Factory
public final class Jackson2ObjectMapperFactory {
    @Singleton
    ObjectMapper objectMapper() {
        return new ObjectMapper();
    }
}
