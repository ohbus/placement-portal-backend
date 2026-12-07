package com.subhrodip.placementportal.communication

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

internal class NoticeControllerTest {
    @Test
    fun publishesReadsReplaysAndMapsProblems() {
        val repository = InMemoryNoticeRepository()
        val controller = NoticeController(
            NoticeService(repository, DirectAudienceResolver(), RecordingAdapter(0), RecordingAdapter(0))
        )
        val command = NoticeCommand(
            INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic",
            listOf(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        )
        val correlation = UUID.randomUUID()
        val created = controller.publish(OPERATOR, "controller-key", correlation.toString(), "test", "MFA_RECENT", command)
        val noticeId = (created.body() as NoticeView).noticeId()
        assertEquals(HttpStatus.CREATED, created.status)
        assertEquals(HttpStatus.OK, controller.find(OPERATOR, noticeId, INSTITUTION, "read", "MFA_RECENT").status)
        assertEquals(
            HttpStatus.OK,
            controller.replay(OPERATOR, noticeId, INSTITUTION, "controller-replay-key-1", "replay", "MFA_RECENT").status
        )
        assertEquals(
            HttpStatus.OK,
            controller.replay(OPERATOR, noticeId, INSTITUTION, "controller-replay-key-2", "replay", "MFA_RECENT").status
        )
        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.replay(OPERATOR, noticeId, INSTITUTION, " ", "replay", "MFA_RECENT").status
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.find(OPERATOR, noticeId, UUID.randomUUID(), "read", "MFA_RECENT").status
        )

        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.publish(
                OPERATOR, "bad-corr", "not-a-uuid", "test", "MFA_RECENT", command
            ).status
        )

        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.publish(
                OPERATOR, "bad", correlation.toString(), "test", "MFA_RECENT",
                NoticeCommand(INSTITUTION, "welcome", 1, "students", "", "body", command.recipients())
            ).status
        )
        assertEquals(
            HttpStatus.CONFLICT,
            controller.publish(
                OPERATOR, "controller-key", correlation.toString(), "test", "MFA_RECENT",
                NoticeCommand(INSTITUTION, "welcome", 2, "students", "Welcome", "Synthetic", command.recipients())
            ).status
        )
        assertEquals(
            HttpStatus.CREATED,
            controller.publish(
                OPERATOR, "trace-key", correlation.toString(),
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "test", "MFA_RECENT", command
            ).status
        )
        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.publish(OPERATOR, "bad-trace", correlation.toString(), "invalid", "test", "MFA_RECENT", command).status
        )
    }

    @Test
    fun unknownNoticesReturnNotFoundForReadAndReplay() {
        val controller = NoticeController(
            NoticeService(InMemoryNoticeRepository(), DirectAudienceResolver(), RecordingAdapter(0), RecordingAdapter(0))
        )
        val missing = UUID.randomUUID()
        assertEquals(
            HttpStatus.NOT_FOUND,
            controller.find(OPERATOR, missing, INSTITUTION, "read", "MFA_RECENT").status
        )
        assertEquals(
            HttpStatus.NOT_FOUND,
            controller.replay(OPERATOR, missing, INSTITUTION, "missing-replay-key", "replay", "MFA_RECENT").status
        )
    }

    @Test
    fun searchesBoundedInstitutionAuditWithoutSensitiveFields() {
        val repository = InMemoryNoticeRepository()
        val controller = NoticeController(
            NoticeService(repository, DirectAudienceResolver(), RecordingAdapter(0), RecordingAdapter(0))
        )
        val command = NoticeCommand(
            INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic",
            listOf(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        )
        val correlation = UUID.randomUUID()
        val noticeId = (controller.publish(OPERATOR, "audit-key", correlation.toString(), "publish", "MFA_RECENT", command)
            .body() as NoticeView).noticeId()

        val response = controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null, "search", "MFA_RECENT", 2, 0)
        assertEquals(HttpStatus.OK, response.status)
        @Suppress("UNCHECKED_CAST")
        val entries = response.body() as List<DeliveryAuditView>
        assertEquals(2, entries.size)
        val lastEntry = entries.last()
        assertEquals(noticeId, lastEntry.noticeId())
        assertEquals(correlation, lastEntry.correlationId())
        assertEquals(lastEntry.eventId(), lastEntry.eventId)
        assertEquals(lastEntry.action(), lastEntry.action)
        assertEquals(lastEntry.outcome(), lastEntry.outcome)
        assertEquals(lastEntry.traceparent(), lastEntry.traceparent)
        assertEquals(lastEntry.occurredAt(), lastEntry.occurredAt)
        assertEquals(lastEntry.integrityHash(), lastEntry.integrityHash)
        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.searchAudit(OPERATOR, INSTITUTION, "bad", null, "search", "MFA_RECENT", 2, 0).status
        )
        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null, "search", "MFA_RECENT", 0, 0).status
        )
        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null, "search", "MFA_RECENT", 101, 0).status
        )
        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null, "search", "MFA_RECENT", 2, -1).status
        )
        assertEquals(
            HttpStatus.UNPROCESSABLE_ENTITY,
            controller.searchAudit(OPERATOR, INSTITUTION, " ", null, "search", "MFA_RECENT", 2, 0).status
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.searchAudit(OPERATOR, UUID.randomUUID(), correlation.toString(), null, "search", "MFA_RECENT", 2, 0).status
        )
    }

    @Test
    fun healthIsUp() {
        assertEquals("UP", HealthController().health()["status"])
    }

    @Test
    fun everyNoticeErrorHasAProblemMapping() {
        val method = NoticeController::class.java.getDeclaredMethod("problem", NoticeException.Code::class.java)
        method.isAccessible = true
        for (code in NoticeException.Code.entries) {
            val response = method.invoke(null, code) as HttpResponse<*>
            val expected = when (code) {
                NoticeException.Code.FORBIDDEN -> HttpStatus.FORBIDDEN
                NoticeException.Code.NOT_FOUND -> HttpStatus.NOT_FOUND
                NoticeException.Code.IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT
                NoticeException.Code.STORAGE_UNAVAILABLE,
                NoticeException.Code.ADAPTER_UNAVAILABLE,
                NoticeException.Code.RETRY_EXHAUSTED -> HttpStatus.SERVICE_UNAVAILABLE
                NoticeException.Code.INVALID_REQUEST -> HttpStatus.UNPROCESSABLE_ENTITY
            }
            assertEquals(expected, response.status)
            assertEquals(
                mapOf(
                    "type" to "https://errors.placementportal.local/communication/${code.name.lowercase()}",
                    "title" to code.name,
                    "status" to expected.code
                ),
                response.body()
            )
        }
    }

    private companion object {
        val INSTITUTION: UUID = UUID.randomUUID()
        val OPERATOR: Authentication = Authentication.build(
            "operator",
            listOf("ROLE_OPERATOR"),
            mapOf("institution_id" to INSTITUTION.toString())
        )
    }
}
