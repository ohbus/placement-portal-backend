package com.subhrodip.placementportal.document

import io.micronaut.configuration.kafka.annotation.KafkaClient
import io.micronaut.configuration.kafka.annotation.KafkaKey
import io.micronaut.configuration.kafka.annotation.Topic
import org.apache.kafka.clients.producer.RecordMetadata

@KafkaClient
interface DocumentEventProducer {
    @Topic("documents.events.v1")
    fun publish(@KafkaKey documentId: String, payload: String): RecordMetadata?

    @Topic("documents.events.v1.dlq")
    fun deadLetter(@KafkaKey documentId: String, payload: String): RecordMetadata
}
