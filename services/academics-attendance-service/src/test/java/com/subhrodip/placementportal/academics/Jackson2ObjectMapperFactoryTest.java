package com.subhrodip.placementportal.academics;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Jackson2ObjectMapperFactoryTest {
    @Test
    void registersMicronautObjectMapperForDomainDates() throws Exception {
        try (ApplicationContext context = ApplicationContext.builder()
                .enableDefaultPropertySources(false)
                .properties(Map.of("kafka.enabled", false))
                .start()) {
            ObjectMapper mapper = context.getBean(ObjectMapper.class);
            assertEquals("\"2026-01-02\"", mapper.writeValueAsString(LocalDate.of(2026, 1, 2)));
        }
    }
}
