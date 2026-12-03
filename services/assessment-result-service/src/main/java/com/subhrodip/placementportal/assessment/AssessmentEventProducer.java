package com.subhrodip.placementportal.assessment;

import io.micronaut.configuration.kafka.annotation.KafkaClient;
import io.micronaut.configuration.kafka.annotation.KafkaKey;
import io.micronaut.configuration.kafka.annotation.Topic;
import org.apache.kafka.clients.producer.RecordMetadata;

@KafkaClient
interface AssessmentEventProducer {
    @Topic("assessment.result.published.v1")
    RecordMetadata resultPublished(@KafkaKey String aggregateId, String payload);

    @Topic("assessment.result.corrected.v1")
    RecordMetadata resultCorrected(@KafkaKey String aggregateId, String payload);

    @Topic("assessment.transcript.generated.v1")
    RecordMetadata transcriptGenerated(@KafkaKey String aggregateId, String payload);

    @Topic("assessment.events.v1.dlq")
    RecordMetadata deadLetter(@KafkaKey String aggregateId, String payload);
}
