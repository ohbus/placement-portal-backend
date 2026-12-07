package com.subhrodip.placementportal.communication

import io.micronaut.context.annotation.Value
import jakarta.inject.Inject
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID

@Singleton
@Named("mailpit")
class MailpitAdapter internal constructor(
    private val endpoint: URI,
    private val sender: String,
    private val client: HttpClient,
    private val timeout: Duration = DEFAULT_TIMEOUT
) : DeliveryAdapter {
    @Inject
    constructor(
        @Value("${'$'}{placementportal.mailpit.endpoint:http://localhost:8025/api/v1/send}") endpoint: String,
        @Value("${'$'}{placementportal.mailpit.sender:no-reply@placementportal.local}") sender: String
    ) : this(URI.create(endpoint), sender, defaultClient(DEFAULT_TIMEOUT), DEFAULT_TIMEOUT)

    override fun send(noticeId: UUID, recipient: RecipientCommand, subject: String, body: String): String {
        val destination = recipient.destination ?: throw NoticeException(NoticeException.Code.INVALID_REQUEST)
        val payload = "{\"From\":{\"Email\":\"${escape(sender)}\"}," +
            "\"To\":[{\"Email\":\"${escape(destination)}\"}]," +
            "\"Subject\":\"${escape(subject)}\",\"Text\":\"${escape(body)}\"}"
        val request = HttpRequest.newBuilder(endpoint)
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
            .build()
        return try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() !in 200..299) throw NoticeException(NoticeException.Code.ADAPTER_UNAVAILABLE)
            "mailpit:$noticeId"
        } catch (exception: NoticeException) {
            throw exception
        } catch (exception: Exception) {
            throw NoticeException(NoticeException.Code.ADAPTER_UNAVAILABLE, exception)
        }
    }

    private fun escape(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }

    private companion object {
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(5)

        fun defaultClient(timeout: Duration): HttpClient = HttpClient.newBuilder()
            .connectTimeout(timeout)
            .build()
    }
}
