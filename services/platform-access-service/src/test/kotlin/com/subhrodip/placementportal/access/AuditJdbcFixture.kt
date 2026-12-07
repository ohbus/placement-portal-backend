package com.subhrodip.placementportal.access

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import javax.sql.DataSource

internal class AuditJdbcFixture {
    val sql = ArrayList<String>()
    val bindings = ArrayList<Map<Int, Any?>>()
    val queries = ArrayList<List<Map<String, Any?>>>()
    var committed: Boolean = false
    var fail: Boolean = false
    var queryIndex: Int = 0

    fun dataSource(): DataSource {
        return proxy(DataSource::class.java) { _, method, _ ->
            if (method.name == "getConnection") {
                if (fail) throw SQLException("synthetic unavailable database")
                connection()
            } else {
                null
            }
        }
    }

    private fun connection(): Connection {
        return proxy(Connection::class.java) { _, method, args ->
            if (method.name == "commit") committed = true
            if (method.name == "prepareStatement") {
                sql.add(args[0] as String)
                val values = HashMap<Int, Any?>()
                bindings.add(values)
                proxy(PreparedStatement::class.java) { _, operation, parameters ->
                    when {
                        operation.name.startsWith("set") -> {
                            values[parameters[0] as Int] = parameters[1]
                            null
                        }

                        operation.name == "executeUpdate" -> 1
                        operation.name == "executeQuery" -> {
                            val rows = queries[queryIndex++]
                            var index = -1
                            proxy(ResultSet::class.java) { _, getter, arguments ->
                                when {
                                    getter.name == "next" -> ++index < rows.size
                                    getter.name.startsWith("get") -> {
                                        val value = rows[index][arguments[0]]
                                        when (getter.name) {
                                            "getInt" -> if (value == null) 0 else (value as Number).toInt()
                                            "getLong" -> if (value == null) 0L else (value as Number).toLong()
                                            "getString" -> value?.toString()
                                            else -> value
                                        }
                                    }

                                    else -> null
                                }
                            }
                        }

                        else -> null
                    }
                }
            } else {
                null
            }
        }
    }

    companion object {
        fun <T> proxy(type: Class<T>, handler: InvocationHandler): T {
            return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
        }
    }
}
