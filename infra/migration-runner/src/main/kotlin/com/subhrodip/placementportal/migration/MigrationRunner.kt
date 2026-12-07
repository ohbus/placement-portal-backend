package com.subhrodip.placementportal.migration

import org.flywaydb.core.Flyway
import java.sql.DriverManager

/** Applies service migrations and grants only DML access to the runtime role. */
object MigrationRunner {
    private const val MAX_ATTEMPTS = 30
    private const val RETRY_DELAY_MILLIS = 2_000L

    @JvmStatic
    fun main(args: Array<String>) = start(System.getenv(), ::migrateOnce, DriverManager::getConnection, Thread::sleep)

    internal fun start(
        environment: Map<String, String>,
        migrate: (Configuration) -> Unit,
        connect: (String, String, String) -> java.sql.Connection,
        sleep: (Long) -> Unit,
    ) {
        val configuration = requiredEnvironment(environment)
        run(
            configuration,
            migrate = { migrate(configuration) },
            connect = connect,
            sleep = sleep,
        )
    }

    internal fun run(
        config: Configuration,
        migrate: () -> Unit,
        connect: (String, String, String) -> java.sql.Connection,
        sleep: (Long) -> Unit,
    ) {
        migrateWithRetry(
            attempts = MAX_ATTEMPTS,
            delayMillis = RETRY_DELAY_MILLIS,
            migrate = migrate,
            sleep = sleep,
        )
        grantRuntimeRole(config, connect)
    }

    internal fun migrateOnce(config: Configuration) {
        Flyway.configure()
            .dataSource(config.url, config.user, config.password)
            .locations(config.locations)
            .load()
            .migrate()
    }

    internal data class Configuration(
        val url: String,
        val user: String,
        val password: String,
        val runtimeRole: String,
        val locations: String,
    )

    internal fun requiredEnvironment(environment: Map<String, String>): Configuration = Configuration(
        url = required(environment, "FLYWAY_URL"),
        user = required(environment, "FLYWAY_USER"),
        password = required(environment, "FLYWAY_PASSWORD"),
        runtimeRole = safeIdentifier(required(environment, "RUNTIME_DB_ROLE")),
        locations = environment["FLYWAY_LOCATIONS"] ?: "classpath:db/migration",
    )

    internal fun migrateWithRetry(
        attempts: Int,
        delayMillis: Long,
        migrate: () -> Unit,
        sleep: (Long) -> Unit,
    ) {
        require(attempts > 0) { "attempts must be positive" }
        var failure: RuntimeException? = null
        repeat(attempts) {
            try {
                migrate()
                return
            } catch (exception: RuntimeException) {
                failure = exception
                if (it + 1 < attempts) sleep(delayMillis)
            }
        }
        throw requireNotNull(failure)
    }

    internal fun grantStatements(role: String): List<String> {
        val identifier = safeIdentifier(role)
        return listOf(
            "revoke create on schema public from public",
            "grant usage on schema public to \"$identifier\"",
            "grant select, insert, update, delete, references on all tables in schema public to \"$identifier\"",
            "grant usage, select, update on all sequences in schema public to \"$identifier\"",
            "alter default privileges grant select, insert, update, delete, references on tables to \"$identifier\"",
            "alter default privileges grant usage, select, update on sequences to \"$identifier\"",
        )
    }

    private fun grantRuntimeRole(
        config: Configuration,
        connect: (String, String, String) -> java.sql.Connection,
    ) {
        connect(config.url, config.user, config.password).use { connection ->
            connection.createStatement().use { statement ->
                grantStatements(config.runtimeRole).forEach(statement::execute)
            }
        }
    }

    private fun required(environment: Map<String, String>, name: String): String =
        environment[name]?.takeIf(String::isNotEmpty) ?: error("$name is required")

    private fun safeIdentifier(value: String): String {
        require(ROLE_PATTERN.matches(value)) { "invalid database role" }
        return value
    }

    private val ROLE_PATTERN = Regex("[a-z_][a-z0-9_]*")
}
