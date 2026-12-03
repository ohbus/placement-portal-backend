package com.subhrodip.placementportal.analytics;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class Jackson2ObjectMapperFactoryTest {
    @Test
    void registersObjectMapperForKafkaConsumer() {
        try (ApplicationContext context = ApplicationContext.builder()
                .enableDefaultPropertySources(false)
                .properties(Map.of("kafka.enabled", false))
                .start()) {
            assertNotNull(context.getBean(ObjectMapper.class));
        }
    }
}
