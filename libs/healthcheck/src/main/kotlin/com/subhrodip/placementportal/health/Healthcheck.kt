package com.subhrodip.placementportal.health

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlin.system.exitProcess

object Healthcheck {
    private const val TIMEOUT_MILLIS = 3_000

    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(probe(args = args))
    }

    fun probe(defaultPort: Int? = null, args: Array<String> = emptyArray()): Int =
        try {
            val port = resolvePort(
                cliPort = args.firstOrNull(),
                micronautPort = System.getenv("MICRONAUT_SERVER_PORT"),
                environmentPort = System.getenv("PORT"),
                defaultPort = defaultPort,
            )
            val connection = URI("http://127.0.0.1:$port/api/v1/health")
                .toURL()
                .openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = TIMEOUT_MILLIS
                connection.readTimeout = TIMEOUT_MILLIS
                connection.instanceFollowRedirects = false
                if (connection.responseCode == HttpURLConnection.HTTP_OK) 0 else 1
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            1
        } catch (_: IllegalArgumentException) {
            1
        }

    internal fun resolvePort(
        cliPort: String?,
        micronautPort: String?,
        environmentPort: String?,
        defaultPort: Int?,
    ): Int {
        val candidate = cliPort ?: micronautPort ?: environmentPort ?: defaultPort?.toString()
            ?: throw IllegalArgumentException("healthcheck port is required")
        return candidate.toIntOrNull()
            ?.takeIf { it in 1..65_535 }
            ?: throw IllegalArgumentException("healthcheck port must be an integer from 1 to 65535")
    }
}
