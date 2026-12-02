package com.subhrodip.placementportal.document;

import io.micronaut.configuration.kafka.annotation.KafkaClient;
import io.micronaut.configuration.kafka.annotation.KafkaKey;
import io.micronaut.configuration.kafka.annotation.Topic;
import org.apache.kafka.clients.producer.RecordMetadata;

@KafkaClient
interface DocumentEventProducer {
    @Topic("documents.events.v1")
    RecordMetadata publish(@KafkaKey String documentId, String payload);

    @Topic("documents.events.v1.dlq")
    RecordMetadata deadLetter(@KafkaKey String documentId, String payload);
}
