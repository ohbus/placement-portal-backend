package com.subhrodip.placementportal.document

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

internal class JdbcStub {
    val rows: MutableMap<UUID, Row> = HashMap()
    val audits: MutableList<String> = ArrayList()
    val outbox: MutableList<String?> = ArrayList()
    var storageFailure: Boolean = false
    var failScanUpdate: Boolean = false
    var omitIntent: Boolean = false
    var rollbackFailure: Boolean = false
    var connectionFailure: Boolean = false
    var uniqueViolationOnInsert: Boolean = false
    var hideIdempotencyLookupOnce: Boolean = false

    fun dataSource(): DataSource {
        return proxy(DataSource::class.java) { _, method, _ ->
            if (method.name == "getConnection") {
                if (connectionFailure) {
                    throw SQLException("synthetic connection failure")
                }
                return@proxy connection()
            }
            defaultValue(method.returnType)
        }
    }

    private fun connection(): Connection {
        return proxy(Connection::class.java) { _, method, args ->
            if (method.name == "prepareStatement") {
                return@proxy statement(args[0] as String)
            }
            if (method.name == "rollback" && rollbackFailure) {
                throw SQLException("synthetic rollback failure")
            }
            defaultValue(method.returnType)
        }
    }

    private fun statement(sql: String): PreparedStatement {
        val parameters: MutableMap<Int, Any?> = HashMap()
        return proxy(PreparedStatement::class.java) { _, method, args ->
            when (method.name) {
                "setObject", "setString", "setBoolean", "setInt" -> {
                    parameters[args[0] as Int] = args[1]
                    null
                }
                "executeQuery" -> resultSet(query(sql, parameters))
                "executeUpdate" -> update(sql, parameters)
                else -> defaultValue(method.returnType)
            }
        }
    }

    private fun query(sql: String, parameters: Map<Int, Any?>): List<Row> {
        if (sql.contains("intent_hash")) {
            if (omitIntent) {
                return emptyList()
            }
            return rows.values.filter { row ->
                row.institutionId == parameters[1] && row.idempotencyKey == parameters[2]
            }
        }
        if (sql.contains("idempotency_key")) {
            if (hideIdempotencyLookupOnce) {
                hideIdempotencyLookupOnce = false
                return emptyList()
            }
            return rows.values.filter { row ->
                row.institutionId == parameters[1] && row.idempotencyKey == parameters[2]
            }
        }
        val documentId = parameters[1] as UUID
        val institutionId = parameters[2] as UUID
        return rows.values.filter { row ->
            row.documentId == documentId && row.institutionId == institutionId
        }
    }

    private fun update(sql: String, parameters: Map<Int, Any?>): Int {
        if (storageFailure || (failScanUpdate && sql.startsWith("update documents set state"))) {
            throw SQLException("synthetic database failure")
        }
        when {
            sql.startsWith("insert into documents") -> {
                if (uniqueViolationOnInsert) {
                    uniqueViolationOnInsert = false
                    throw SQLException("duplicate key", "23505")
                }
                val row = Row(
                    parameters[1] as UUID,
                    parameters[2] as UUID,
                    parameters[3] as String,
                    parameters[4] as String,
                    parameters[5] as String,
                    parameters[6] as String,
                    parameters[7] as String,
                    DocumentState.PENDING_SCAN,
                    parameters[8] as String,
                    parameters[9] as String,
                    null
                )
                rows[row.documentId] = row
            }
            sql.startsWith("update documents set state = 'FAILED'") -> {
                val row = rows[parameters[2]]
                if (row != null) {
                    row.state = DocumentState.FAILED
                    row.scanDetail = parameters[1] as String?
                }
            }
            sql.startsWith("update documents set state") -> {
                val row = rows[parameters[3]]
                if (row != null) {
                    row.state = DocumentState.valueOf(parameters[1] as String)
                    row.scanDetail = parameters[2] as String?
                }
            }
            sql.startsWith("insert into document_audit") -> {
                audits.add("${parameters[3]}:${parameters[4]}")
            }
            sql.startsWith("insert into document_outbox") -> {
                outbox.add(parameters[5] as String?)
            }
        }
        return 1
    }

    private fun resultSet(values: List<Row>): ResultSet {
        return proxy(ResultSet::class.java, ResultSetHandler(values))
    }

    internal class Row(
        val documentId: UUID,
        val institutionId: UUID,
        val ownerReference: String,
        val filename: String,
        val contentType: String,
        val checksum: String,
        val objectKey: String,
        var state: DocumentState,
        val idempotencyKey: String,
        val intentHash: String,
        var scanDetail: String?
    )

    private class ResultSetHandler(private val rows: List<Row>) : InvocationHandler {
        private var index = -1

        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.name == "next") {
                return ++index < rows.size
            }
            if (index < 0 || index >= rows.size) {
                return defaultValue(method.returnType)
            }
            val row = rows[index]
            if (method.name == "getObject") {
                if (args != null && args.size == 2) {
                    return value(row, args[0] as String)
                }
                return value(row, args?.get(0))
            }
            if (method.name == "getString") {
                return value(row, args?.get(0))?.toString()
            }
            return defaultValue(method.returnType)
        }

        private fun value(row: Row, key: Any?): Any? {
            if (key is Int) {
                return when (key) {
                    1 -> row.intentHash
                    else -> null
                }
            }
            return when (key as String) {
                "document_id" -> row.documentId
                "institution_id" -> row.institutionId
                "owner_reference" -> row.ownerReference
                "filename" -> row.filename
                "content_type" -> row.contentType
                "checksum_sha256" -> row.checksum
                "state" -> row.state.name
                "object_key" -> row.objectKey
                "intent_hash" -> row.intentHash
                else -> null
            }
        }
    }

    private companion object {
        fun <T> proxy(type: Class<T>, handler: InvocationHandler): T {
            return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
        }

        fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) {
                return null
            }
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Double::class.javaPrimitiveType -> 0.0
                Float::class.javaPrimitiveType -> 0f
                Short::class.javaPrimitiveType -> 0.toShort()
                Byte::class.javaPrimitiveType -> 0.toByte()
                Char::class.javaPrimitiveType -> '\u0000'
                else -> null
            }
        }
    }
}
