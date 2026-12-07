package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton

@Factory
class Jackson2ObjectMapperFactory {
    @Singleton
    internal fun objectMapper(): ObjectMapper = ObjectMapper()
}
