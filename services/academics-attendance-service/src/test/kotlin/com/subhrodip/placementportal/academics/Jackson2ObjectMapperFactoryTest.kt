package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

class Jackson2ObjectMapperFactoryTest {
    @Test
    fun registersMicronautObjectMapperForDomainDates() {
        ApplicationContext.builder()
            .enableDefaultPropertySources(false)
            .properties(mapOf("kafka.enabled" to false))
            .start()
            .use { context ->
                val mapper = context.getBean(ObjectMapper::class.java)
                assertEquals("\"2026-01-02\"", mapper.writeValueAsString(LocalDate.of(2026, 1, 2)))
            }
    }
}
