package com.subhrodip.placementportal.document

import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

internal class DocumentOutboxPublisherTest {
    @Test
    fun publishesAndMarksAnAvailableEvent() {
        val fixture = Fixture()
        val publisher = DocumentOutboxPublisher(fixture.dataSource, fixture.producer(true))

        publisher.publishAvailable()

        assertEquals(1, fixture.publishedUpdates)
    }

    @Test
    fun leavesEventRetryableWhenBrokerDoesNotAcknowledge() {
        val fixture = Fixture()
        val publisher = DocumentOutboxPublisher(fixture.dataSource, fixture.producer(false))

        publisher.publishAvailable()

        assertEquals(0, fixture.publishedUpdates)
    }

    @Test
    fun leavesEventRetryableWhenBrokerThrows() {
        val fixture = Fixture()
        val publisher = DocumentOutboxPublisher(fixture.dataSource, fixture.producerThrows())

        publisher.publishAvailable()

        assertEquals(0, fixture.publishedUpdates)
    }

    @Test
    fun recordsStorageFailureWithoutEscapingScheduler() {
        val failing = Fixture.proxy(DataSource::class.java) { _, method, _ ->
            if (method.name == "getConnection") throw SQLException("down")
            Fixture.defaultValue(method.returnType)
        }
        val fixture = Fixture()
        DocumentOutboxPublisher(failing, fixture.producer(true)).publishAvailable()
        assertEquals(0, fixture.publishedUpdates)
    }

    private class Fixture {
        private val eventId = UUID.randomUUID()
        private val documentId = UUID.randomUUID()
        var publishedUpdates = 0
        val dataSource: DataSource = proxy(DataSource::class.java) { _, method, _ ->
            if (method.name == "getConnection") connection() else defaultValue(method.returnType)
        }

        private fun connection(): Connection {
            return proxy(Connection::class.java) { _, method, args ->
                if (method.name == "prepareStatement") return@proxy statement(args[0] as String)
                defaultValue(method.returnType)
            }
        }

        private fun statement(sql: String): PreparedStatement {
            return proxy(PreparedStatement::class.java) { _, method, _ ->
                when (method.name) {
                    "executeQuery" -> resultSet()
                    "executeUpdate" -> {
                        publishedUpdates++
                        1
                    }
                    else -> defaultValue(method.returnType)
                }
            }
        }

        private fun resultSet(): ResultSet {
            return proxy(ResultSet::class.java, object : InvocationHandler {
                private var read = false

                override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
                    if (method.name == "next") return !read && run { read = true; true }
                    if (method.name == "getObject") {
                        return if (args?.get(0) == "event_id") eventId else documentId
                    }
                    if (method.name == "getString") return "{}"
                    return defaultValue(method.returnType)
                }
            })
        }

        fun producer(acknowledge: Boolean): DocumentEventProducer {
            return proxy(DocumentEventProducer::class.java) { _, _, _ ->
                if (acknowledge) RecordMetadata(TopicPartition("documents.events.v1", 0), 0, 0, 0L, 0, 0) else null
            }
        }

        fun producerThrows(): DocumentEventProducer {
            return proxy(DocumentEventProducer::class.java) { _, _, _ ->
                throw IllegalStateException("broker down")
            }
        }

        companion object {
            fun <T> proxy(type: Class<T>, handler: InvocationHandler): T {
                return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
            }

            fun defaultValue(type: Class<*>): Any? {
                if (!type.isPrimitive) return null
                return when (type) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        }
    }
}
