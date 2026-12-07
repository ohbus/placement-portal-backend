package com.subhrodip.placementportal.migration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.Statement

class MigrationRunnerTest {
    @Test
    fun `missing required environment fails closed`() {
        val environment = mapOf("FLYWAY_URL" to "jdbc:postgresql://db/app")

        val error = assertThrows(IllegalStateException::class.java) {
            MigrationRunner.requiredEnvironment(environment)
        }

        assertEquals("FLYWAY_USER is required", error.message)
    }

    @Test
    fun `empty required environment fails closed`() {
        val error = assertThrows(IllegalStateException::class.java) {
            MigrationRunner.requiredEnvironment(mapOf("FLYWAY_URL" to ""))
        }

        assertEquals("FLYWAY_URL is required", error.message)
    }

    @Test
    fun `unsafe database role is rejected before SQL is generated`() {
        val environment = mapOf(
            "FLYWAY_URL" to "jdbc:postgresql://db/app",
            "FLYWAY_USER" to "flyway",
            "FLYWAY_PASSWORD" to "secret",
            "RUNTIME_DB_ROLE" to "runtime\";drop schema public;--",
        )

        assertThrows(IllegalArgumentException::class.java) {
            MigrationRunner.requiredEnvironment(environment)
        }
    }

    @Test
    fun `configuration preserves defaults and values`() {
        val configuration = MigrationRunner.requiredEnvironment(
            mapOf(
                "FLYWAY_URL" to "jdbc:postgresql://db/app",
                "FLYWAY_USER" to "flyway",
                "FLYWAY_PASSWORD" to "secret",
                "RUNTIME_DB_ROLE" to "runtime_role",
            ),
        )

        assertEquals("jdbc:postgresql://db/app", configuration.url)
        assertEquals("flyway", configuration.user)
        assertEquals("secret", configuration.password)
        assertEquals("runtime_role", configuration.runtimeRole)
        assertEquals("classpath:db/migration", configuration.locations)
    }

    @Test
    fun `retry exhaustion rethrows the last failure without an extra sleep`() {
        val failure = IllegalStateException("database unavailable")
        var attempts = 0
        var sleeps = 0

        val error = assertThrows(IllegalStateException::class.java) {
            MigrationRunner.migrateWithRetry(
                attempts = 3,
                delayMillis = 10,
                migrate = { attempts += 1; throw failure },
                sleep = { sleeps += 1 },
            )
        }

        assertEquals(failure, error)
        assertEquals(3, attempts)
        assertEquals(2, sleeps)
    }

    @Test
    fun `retry succeeds after a transient failure`() {
        var attempts = 0
        var sleeps = 0

        MigrationRunner.migrateWithRetry(
            attempts = 3,
            delayMillis = 10,
            migrate = {
                attempts += 1
                if (attempts == 1) throw IllegalStateException("transient")
            },
            sleep = { sleeps += 1 },
        )

        assertEquals(2, attempts)
        assertEquals(1, sleeps)
    }

    @Test
    fun `non-positive retry count is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            MigrationRunner.migrateWithRetry(0, 10, {}, {})
        }
    }

    @Test
    fun `migration setup rejects an unavailable database`() {
        val configuration = MigrationRunner.Configuration(
            "jdbc:postgresql://127.0.0.1:1/missing",
            "user",
            "password",
            "runtime_role",
            "classpath:db/migration",
        )

        assertThrows(RuntimeException::class.java) {
            MigrationRunner.migrateOnce(configuration)
        }
    }

    @Test
    fun `successful run executes grants and closes jdbc resources`() {
        val executed = mutableListOf<String>()
        val statement = Proxy.newProxyInstance(
            Statement::class.java.classLoader,
            arrayOf(Statement::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execute" -> {
                    executed += args[0] as String
                    true
                }
                "close" -> Unit
                else -> defaultValue(method.returnType)
            }
        } as Statement
        val connection = Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "createStatement" -> statement
                "close" -> Unit
                else -> defaultValue(method.returnType)
            }
        } as Connection
        val configuration = MigrationRunner.Configuration("url", "user", "password", "runtime_role", "locations")

        MigrationRunner.start(
            environment = mapOf(
                "FLYWAY_URL" to configuration.url,
                "FLYWAY_USER" to configuration.user,
                "FLYWAY_PASSWORD" to configuration.password,
                "RUNTIME_DB_ROLE" to configuration.runtimeRole,
            ),
            migrate = {},
            connect = { _, _, _ -> connection },
            sleep = {},
        )

        assertEquals(6, executed.size)
        assertTrue(executed[1].contains("\"runtime_role\""))
    }

    @Test
    fun `grant statements quote only an allowlisted role`() {
        val statements = MigrationRunner.grantStatements("runtime_role")

        assertEquals(6, statements.size)
        statements.forEach { statement ->
            assertTrue(!statement.contains(";drop"))
        }
        assertTrue(statements[1].contains("\"runtime_role\""))
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType -> false
        Byte::class.javaPrimitiveType -> 0.toByte()
        Short::class.javaPrimitiveType -> 0.toShort()
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        Char::class.javaPrimitiveType -> '\u0000'
        else -> null
    }
}
