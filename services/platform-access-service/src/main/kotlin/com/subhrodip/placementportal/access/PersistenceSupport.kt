package com.subhrodip.placementportal.access

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.util.UUID

internal object PersistenceSupport {
    fun insertOutbox(
        connection: Connection,
        eventId: String,
        topic: String,
        key: String,
        payload: String,
        correlationId: UUID,
        traceparent: String?
    ) {
        connection.prepareStatement(
            """
            insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, correlation_id,
                traceparent, retryable, max_attempts, retry_status)
            values (?, ?, ?, cast(? as jsonb), 0, now(), ?, ?, true, 5, 'PENDING')
            """.trimIndent()
        ).use { statement ->
            statement.setObject(1, UUID.fromString(eventId))
            statement.setString(2, topic)
            statement.setString(3, key)
            statement.setString(4, payload)
            statement.setObject(5, correlationId)
            statement.setString(6, traceparent)
            statement.executeUpdate()
        }
    }

    fun fingerprint(vararg values: Any?): String {
        val canonical = StringBuilder()
        for (value in values) {
            val text = value?.toString()
            if (text == null) {
                canonical.append("-1:")
            } else {
                canonical.append(text.length).append(':').append(text)
            }
        }
        return sha256(canonical.toString())
    }

    fun sha256(value: String): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
            val result = StringBuilder(64)
            for (item in digest) {
                result.append("%02x".format(item))
            }
            result.toString()
        } catch (e: NoSuchAlgorithmException) {
            throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
        }
    }
}
