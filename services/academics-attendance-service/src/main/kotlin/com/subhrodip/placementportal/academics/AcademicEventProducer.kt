package com.subhrodip.placementportal.academics
import io.micronaut.configuration.kafka.annotation.KafkaClient
import io.micronaut.configuration.kafka.annotation.KafkaKey
import io.micronaut.configuration.kafka.annotation.Topic
import org.apache.kafka.clients.producer.RecordMetadata
@KafkaClient interface AcademicEventProducer { @Topic("academics.events.v1") fun publish(@KafkaKey aggregateId: String, payload: String): RecordMetadata?; @Topic("academics.events.v1.dlq") fun deadLetter(@KafkaKey aggregateId: String, payload: String): RecordMetadata? }
