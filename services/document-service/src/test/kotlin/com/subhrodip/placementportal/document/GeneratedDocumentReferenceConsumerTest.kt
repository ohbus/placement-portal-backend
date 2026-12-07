package com.subhrodip.placementportal.document

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import javax.sql.DataSource

internal class GeneratedDocumentReferenceConsumerTest {
    @Test
    fun rejectsNonPrivateTranscriptReferencesBeforeStorage() {
        val consumer = GeneratedDocumentReferenceConsumer(null, ObjectMapper())
        val payload = "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\"," +
            "\"id\":\"00000000-0000-0000-0000-000000000001\"," +
            "\"institutionId\":\"00000000-0000-0000-0000-000000000002\"," +
            "\"aggregateId\":\"00000000-0000-0000-0000-000000000003\"," +
            "\"correlationId\":\"00000000-0000-0000-0000-000000000004\"," +
            "\"data\":{\"studentId\":\"00000000-0000-0000-0000-000000000005\"," +
            "\"resultVersionId\":\"00000000-0000-0000-0000-000000000006\"," +
            "\"documentReference\":\"https://public.invalid/transcript\"}}"
        assertThrows(IllegalArgumentException::class.java) { consumer.consume(payload) }
    }

    @Test
    fun projectsPrivateTranscriptReferenceWithoutCopyingBytes() {
        ApplicationContext.builder()
            .enableDefaultPropertySources(false)
            .properties(mapOf("kafka.enabled" to false))
            .build()
            .registerSingleton(DataSource::class.java, dataSource())
            .start()
            .use { context ->
                val consumer = context.getBean(GeneratedDocumentReferenceConsumer::class.java)
                assertDoesNotThrow { consumer.consume(validPayload("private://transcripts/one")) }
            }
    }

    @Test
    fun rejectsMalformedEnvelopeAndInvalidReference() {
        val consumer = GeneratedDocumentReferenceConsumer(dataSource(), ObjectMapper())
        assertThrows(IllegalArgumentException::class.java) { consumer.consume("{}") }
        assertThrows(IllegalArgumentException::class.java) { consumer.consume(validPayload("private://wrong/one")) }
    }

    @Test
    fun acceptsOptionalTraceparentAndRejectsBadUuid() {
        val consumer = GeneratedDocumentReferenceConsumer(dataSource(), ObjectMapper())
        assertDoesNotThrow {
            consumer.consume(
                validPayload("private://transcripts/two")
                    .replace("\"data\"", "\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\",\"data\"")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            consumer.consume(validPayload("private://transcripts/two").replace("000000000001", "not-a-uuid"))
        }
    }

    @Test
    fun mapsStorageFailureToBoundedDocumentError() {
        val failing = proxy(DataSource::class.java) { _, method, _ ->
            if (method.name == "getConnection") throw SQLException("down")
            null
        }
        val consumer = GeneratedDocumentReferenceConsumer(failing, ObjectMapper())
        val failure = assertThrows(IllegalArgumentException::class.java) {
            consumer.consume(validPayload("private://transcripts/three"))
        }
        assertTrue(failure.cause is DocumentException)
    }

    @Test
    fun rejectsMissingAndMismatchedRequiredFields() {
        val consumer = GeneratedDocumentReferenceConsumer(dataSource(), ObjectMapper())
        assertThrows(IllegalArgumentException::class.java) {
            consumer.consume(validPayload("private://transcripts/four").replace("\"v1\"", "\"v2\""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            consumer.consume(
                validPayload("private://transcripts/four")
                    .replace("\"documentReference\":\"private://transcripts/four\"", "\"documentReference\":\"\"")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            consumer.consume(validPayload("private://transcripts/four").replace("\"data\":{", "\"other\":{"))
        }
    }

    private companion object {
        fun validPayload(reference: String): String {
            return "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\"," +
                "\"id\":\"00000000-0000-0000-0000-000000000001\"," +
                "\"institutionId\":\"00000000-0000-0000-0000-000000000002\"," +
                "\"aggregateId\":\"00000000-0000-0000-0000-000000000003\"," +
                "\"correlationId\":\"00000000-0000-0000-0000-000000000004\"," +
                "\"data\":{\"studentId\":\"00000000-0000-0000-0000-000000000005\"," +
                "\"resultVersionId\":\"00000000-0000-0000-0000-000000000006\"," +
                "\"documentReference\":\"$reference\"}}"
        }

        fun dataSource(): DataSource {
            val statement = proxy(PreparedStatement::class.java) { _, method, _ ->
                if (method.name == "executeUpdate") 1 else null
            }
            val connection = proxy(Connection::class.java) { _, method, _ ->
                if (method.name == "prepareStatement") statement else null
            }
            return proxy(DataSource::class.java) { _, method, _ ->
                if (method.name == "getConnection") connection else null
            }
        }

        fun <T> proxy(type: Class<T>, handler: InvocationHandler): T {
            return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
        }
    }
}
