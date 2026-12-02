package com.subhrodip.placementportal.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.annotation.Factory;
import jakarta.inject.Singleton;

@Factory
public final class Jackson2ObjectMapperFactory {
    @Singleton
    ObjectMapper objectMapper() {
        return new ObjectMapper();
    }
}
