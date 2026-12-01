package com.subhrodip.placementportal.academics;

import io.micronaut.configuration.kafka.annotation.KafkaClient;
import io.micronaut.configuration.kafka.annotation.KafkaKey;
import io.micronaut.configuration.kafka.annotation.Topic;
import org.apache.kafka.clients.producer.RecordMetadata;

@KafkaClient
public interface AcademicEventProducer {
    @Topic("academics.events.v1")
    RecordMetadata publish(@KafkaKey String aggregateId, String payload);

    @Topic("academics.events.v1.dlq")
    RecordMetadata deadLetter(@KafkaKey String aggregateId, String payload);
}
