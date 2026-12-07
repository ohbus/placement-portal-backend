package com.subhrodip.placementportal.analytics

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

internal class Jackson2ObjectMapperFactoryTest {
    @Test
    fun registersObjectMapperForKafkaConsumer() {
        ApplicationContext.builder()
            .enableDefaultPropertySources(false)
            .properties(mapOf("kafka.enabled" to false))
            .start()
            .use { context ->
                assertNotNull(context.getBean(ObjectMapper::class.java))
            }
    }
}
