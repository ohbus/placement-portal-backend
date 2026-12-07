package com.subhrodip.placementportal.admissions

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

class DocumentReferenceProjectionTest {
    @Test
    fun acceptsCleanAndQuarantinedEvents() {
        ApplicationContext.builder()
            .enableDefaultPropertySources(false)
            .properties(mapOf("kafka.enabled" to false))
            .build()
            .registerSingleton(DataSource::class.java, dataSource())
            .start()
            .use { context ->
                assertNotNull(context.getBean(AdmissionService::class.java))
                val projection = context.getBean(DocumentReferenceProjection::class.java)
                assertDoesNotThrow { projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600))) }
                assertDoesNotThrow { projection.consume(event("QUARANTINED", HASH, Instant.now().plusSeconds(600))) }
            }
    }

    @Test
    fun rejectsMalformedEnvelopeAndFields() {
        val projection = DocumentReferenceProjection(dataSource(), ObjectMapper())
        assertThrows(IllegalArgumentException::class.java) { projection.consume("{}") }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600)).replace("\"id\":\"$EVENT\",", ""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", "bad", Instant.now().plusSeconds(600)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", HASH, Instant.now().minusSeconds(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("UNKNOWN", HASH, Instant.now().plusSeconds(600)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600)).replace("\"ownerHash\"", "\"missingHash\""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600)).replace("\"specversion\":\"1.0\"", "\"specversion\":1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600)).replace("\"schemaVersion\":\"v1\"", "\"schemaVersion\":\" \""))
        }
    }

    @Test
    fun rejectsWrongSchemaAndType() {
        val projection = DocumentReferenceProjection(dataSource(), ObjectMapper())
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600)).replace("\"schemaVersion\":\"v1\"", "\"schemaVersion\":\"v2\""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600)).replace("document.scan.completed", "other.event"))
        }
    }

    @Test
    fun ignoresAlreadyReceivedEvent() {
        val projection = DocumentReferenceProjection(dataSourceReturning(0), ObjectMapper())
        assertDoesNotThrow { projection.consume(event("AVAILABLE", HASH, Instant.now().plusSeconds(600))) }
    }

    companion object {
        private val DOCUMENT = UUID.randomUUID()
        private val INSTITUTION = UUID.randomUUID()
        private val EVENT = UUID.randomUUID()
        private const val HASH = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        private fun event(status: String, hash: String, expiresAt: Instant): String =
            "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\",\"id\":\"$EVENT\"," +
                "\"type\":\"document.scan.completed\",\"data\":{" +
                "\"documentId\":\"$DOCUMENT\",\"institutionId\":\"$INSTITUTION\"," +
                "\"scanStatus\":\"$status\",\"ownerHash\":\"$hash\"," +
                "\"expiresAt\":\"$expiresAt\"}}"

        private fun dataSource(): DataSource = dataSourceReturning(1)

        private fun dataSourceReturning(updateCount: Int): DataSource {
            val statement = proxy(PreparedStatement::class.java, InvocationHandler { _, method, _ ->
                if (method.name == "executeUpdate") updateCount else defaultValue(method.returnType)
            })
            val connection = proxy(Connection::class.java, InvocationHandler { _, method, _ ->
                if (method.name == "prepareStatement") statement else defaultValue(method.returnType)
            })
            return proxy(DataSource::class.java, InvocationHandler { _, method, _ ->
                if (method.name == "getConnection") connection else defaultValue(method.returnType)
            })
        }

        private fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Byte::class.javaPrimitiveType -> 0.toByte()
                Short::class.javaPrimitiveType -> 0.toShort()
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0F
                Double::class.javaPrimitiveType -> 0.0
                Char::class.javaPrimitiveType -> '\u0000'
                else -> null
            }
        }

        private fun <T> proxy(type: Class<T>, handler: InvocationHandler): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }
}
