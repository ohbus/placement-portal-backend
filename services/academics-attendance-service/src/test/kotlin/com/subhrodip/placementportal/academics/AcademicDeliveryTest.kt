package com.subhrodip.placementportal.academics

import org.apache.kafka.clients.producer.RecordMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

class AcademicDeliveryTest {
    @Test
    fun publishesOutboxAndRecordsDeliveryMetric() {
        val jdbc = FakeJdbc()
        val producer = producer(fail = false, nullAck = false)
        AcademicOutboxPublisher(jdbc.dataSource(), producer).publishAvailable()
        assertEquals(1, jdbc.updates)
        assertEquals(1, jdbc.commits)
    }

    @Test
    fun retriesOutboxWhenBrokerFailsAndDoesNotAbortBatch() {
        val jdbc = FakeJdbc()
        AcademicOutboxPublisher(jdbc.dataSource(), producer(fail = true, nullAck = false)).publishAvailable()
        assertEquals(1, jdbc.updates)
        assertEquals(1, jdbc.commits)
    }

    @Test
    fun treatsMissingBrokerAcknowledgementAsRetryable() {
        val jdbc = FakeJdbc()
        AcademicOutboxPublisher(jdbc.dataSource(), producer(fail = false, nullAck = true)).publishAvailable()
        assertEquals(1, jdbc.updates)
    }

    @Test
    fun recordsStorageFailureWithoutThrowingFromScheduledPoll() {
        val jdbc = FakeJdbc()
        jdbc.failConnection = true
        AcademicOutboxPublisher(jdbc.dataSource(), producer(fail = false, nullAck = false)).publishAvailable()
        assertEquals(0, jdbc.commits)
    }

    @Test
    fun inboxProcessesOnceAndSuppressesCompletedDuplicate() {
        val jdbc = FakeJdbc()
        val processor = AcademicInboxProcessor(jdbc.dataSource())
        val deliveries = intArrayOf(0)
        processor.process(EVENT, INSTITUTION, "attendance.marked", "{}") { _, _, _, _ -> deliveries[0]++ }
        jdbc.noClaim = true
        processor.process(EVENT, INSTITUTION, "attendance.marked", "{}") { _, _, _, _ -> deliveries[0]++ }
        assertEquals(1, deliveries[0])
    }

    @Test
    fun inboxRejectsEventIdReuseAcrossInstitutions() {
        val jdbc = FakeJdbc()
        jdbc.noClaim = true
        jdbc.inboxIdentityMismatch = true
        val processor = AcademicInboxProcessor(jdbc.dataSource())
        assertThrows(AcademicException::class.java) {
            processor.process(EVENT, INSTITUTION, "attendance.marked", "{}") { _, _, _, _ -> }
        }
    }

    @Test
    fun inboxMovesFailedNotificationToRetryStateAndPropagatesFailure() {
        val jdbc = FakeJdbc()
        val processor = AcademicInboxProcessor(jdbc.dataSource())
        assertThrows(IllegalStateException::class.java) {
            processor.process(EVENT, INSTITUTION, "attendance.marked", "{}") { _, _, _, _ ->
                throw IllegalStateException("mail unavailable")
            }
        }
        assertEquals(2, jdbc.updates)
    }

    @Test
    fun inboxRejectsInvalidInputAndDatabaseFailure() {
        val processor = AcademicInboxProcessor(FakeJdbc().dataSource())
        assertThrows(AcademicException::class.java) { processor.process(null, INSTITUTION, "event", "{}") { _, _, _, _ -> } }
        assertThrows(AcademicException::class.java) { processor.process(EVENT, null, "event", "{}") { _, _, _, _ -> } }
        assertThrows(AcademicException::class.java) { processor.process(EVENT, INSTITUTION, null, "{}") { _, _, _, _ -> } }
        assertThrows(AcademicException::class.java) { processor.process(EVENT, INSTITUTION, " ", "{}") { _, _, _, _ -> } }
        assertThrows(AcademicException::class.java) { processor.process(EVENT, INSTITUTION, "event", null) { _, _, _, _ -> } }
        assertThrows(AcademicException::class.java) { processor.process(EVENT, INSTITUTION, "event", "{}", null) }
        val jdbc = FakeJdbc()
        jdbc.failConnection = true
        val failing = AcademicInboxProcessor(jdbc.dataSource())
        assertThrows(AcademicException::class.java) { failing.process(EVENT, INSTITUTION, "event", "{}") { _, _, _, _ -> } }
    }

    private class FakeJdbc {
        var noClaim = false
        var inboxIdentityMismatch = false
        var failConnection = false
        var updates = 0
        var commits = 0
        var sql = ""

        fun dataSource(): DataSource = Proxy.newProxyInstance(
            DataSource::class.java.classLoader,
            arrayOf(DataSource::class.java),
            InvocationHandler { _, method, _ ->
                if ("getConnection" == method.name) {
                    if (failConnection) throw SQLException("database unavailable")
                    connection()
                } else {
                    defaultValue(method.returnType)
                }
            },
        ) as DataSource

        private fun connection(): Connection = Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
            InvocationHandler { _, method, args ->
                when (method.name) {
                    "prepareStatement" -> {
                        sql = args?.get(0).toString()
                        statement()
                    }
                    "commit" -> {
                        commits++
                        null
                    }
                    "rollback", "close", "setAutoCommit" -> null
                    else -> defaultValue(method.returnType)
                }
            },
        ) as Connection

        private fun statement(): PreparedStatement = Proxy.newProxyInstance(
            PreparedStatement::class.java.classLoader,
            arrayOf(PreparedStatement::class.java),
            InvocationHandler { _, method, _ ->
                when (method.name) {
                    "executeQuery" -> rows()
                    "executeUpdate" -> {
                        updates++
                        if (sql.contains("insert into academic_inbox") && noClaim) 0 else 1
                    }
                    "close" -> null
                    else -> defaultValue(method.returnType)
                }
            },
        ) as PreparedStatement

        private fun rows(): ResultSet {
            val first = booleanArrayOf(true)
            return Proxy.newProxyInstance(
                ResultSet::class.java.classLoader,
                arrayOf(ResultSet::class.java),
                InvocationHandler { _, method, args ->
                    when (method.name) {
                        "next" -> {
                            val value = first[0]
                            first[0] = false
                            value
                        }
                        "getObject" -> when {
                            args != null && args.size == 2 -> UUID.randomUUID()
                            sql.startsWith("select institution_id") -> if (inboxIdentityMismatch) UUID.randomUUID() else INSTITUTION
                            else -> UUID.randomUUID()
                        }
                        "getString" -> if (sql.startsWith("select institution_id")) "attendance.marked" else "{}"
                        "getBoolean" -> !inboxIdentityMismatch
                        "getInt" -> 0
                        "close" -> null
                        else -> defaultValue(method.returnType)
                    }
                },
            ) as ResultSet
        }
    }

    companion object {
        private val EVENT = UUID.randomUUID()
        private val INSTITUTION = UUID.randomUUID()

        private fun producer(fail: Boolean, nullAck: Boolean): AcademicEventProducer = object : AcademicEventProducer {
            override fun publish(aggregateId: String, payload: String): RecordMetadata? {
                if (fail) throw IllegalStateException("broker unavailable")
                return if (nullAck) null else RecordMetadata(null, 0, 0, 0, 0, 0)
            }

            override fun deadLetter(aggregateId: String, payload: String): RecordMetadata =
                RecordMetadata(null, 0, 0, 0, 0, 0)
        }

        private fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Double::class.javaPrimitiveType -> 0.0
                Float::class.javaPrimitiveType -> 0F
                Short::class.javaPrimitiveType -> 0.toShort()
                Byte::class.javaPrimitiveType -> 0.toByte()
                Char::class.javaPrimitiveType -> '\u0000'
                else -> null
            }
        }
    }
}
