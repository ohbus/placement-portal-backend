package com.subhrodip.placementportal.document

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton

@Factory
class Jackson2ObjectMapperFactory {
    @Singleton
    fun objectMapper(): ObjectMapper = ObjectMapper()
}
