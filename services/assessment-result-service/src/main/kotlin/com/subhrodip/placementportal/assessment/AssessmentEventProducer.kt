package com.subhrodip.placementportal.assessment

import io.micronaut.configuration.kafka.annotation.KafkaClient
import io.micronaut.configuration.kafka.annotation.KafkaKey
import io.micronaut.configuration.kafka.annotation.Topic
import org.apache.kafka.clients.producer.RecordMetadata

@KafkaClient
internal interface AssessmentEventProducer {
    @Topic("assessment.result.published.v1")
    fun resultPublished(@KafkaKey aggregateId: String, payload: String): RecordMetadata?

    @Topic("assessment.result.corrected.v1")
    fun resultCorrected(@KafkaKey aggregateId: String, payload: String): RecordMetadata?

    @Topic("assessment.transcript.generated.v1")
    fun transcriptGenerated(@KafkaKey aggregateId: String, payload: String): RecordMetadata?

    @Topic("assessment.events.v1.dlq")
    fun deadLetter(@KafkaKey aggregateId: String, payload: String): RecordMetadata?
}
