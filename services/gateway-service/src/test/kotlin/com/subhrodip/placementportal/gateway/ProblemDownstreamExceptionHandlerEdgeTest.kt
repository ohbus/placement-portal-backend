package com.subhrodip.placementportal.gateway

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.exceptions.HttpClientResponseException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class ProblemDownstreamExceptionHandlerEdgeTest {
    @Test
    fun rejectsStatusMismatchAndNonCanonicalRequestIdentifier() {
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.status<Any>(HttpStatus.BAD_REQUEST).contentType("application/problem+json")
                .body(validProblem())
        )
        assertEquals(
            503,
            ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET<Any>("/").header("X-Correlation-Id", CORRELATION_ID),
                exception
            ).status.code
        )
        val shortened = validProblem().replace("\"requestId\":\"$CORRELATION_ID\"", "\"requestId\":\"0-0-0-0-1\"")
        assertEquals(503, handle("application/problem+json", shortened).status.code)
    }

    @Test
    fun wrongContentTypeNeverPassesThroughBody() {
        val response = handle("text/plain", validProblem())

        assertEquals(503, response.status.code)
    }

    @Test
    fun governedProblemCanContainSafeOptionalFields() {
        val body = PREFIX + ",\"instance\":\"/api/v1/topology\",\"messageKey\":\"errors.authorization.denied\"," +
            "\"violations\":[{\"field\":\"name\",\"message\":\"invalid\"," +
            "\"messageKey\":\"errors.validation.invalid\",\"rejectedValue\":\"plain\"}]}"

        val response = handle("application/problem+json", body)

        assertEquals(403, response.status.code)
    }

    @Test
    fun malformedAndIdentityMismatchesAreDependencyFailures() {
        val invalid = arrayOf(
            "not-json",
            "null",
            "[]",
            PREFIX.replace("\"status\":403", "\"status\":403.5") + "}",
            PREFIX.replace("\"errorName\":\"ACCESS_DENIED\"", "\"errorName\":\"NO_SUCH_ERROR\"") + "}",
            PREFIX.replace("\"title\":\"Access denied\"", "\"title\":\"forged\"") + "}",
            PREFIX.replace("\"numericCode\":900201", "\"numericCode\":900202") + "}",
            PREFIX.replace("\"requestId\":\"$CORRELATION_ID\"", "\"requestId\":\"not-a-uuid\"") + "}",
            PREFIX.replace("\"timestamp\":\"2026-01-01T00:00:00Z\"", "\"timestamp\":\"yesterday\"") + "}",
            "$PREFIX,\"extra\":true}",
            PREFIX.replace(
                "\"correlationId\":\"$CORRELATION_ID\"",
                "\"correlationId\":\"00000000-0000-0000-0000-000000000002\""
            ) + "}",
            PREFIX.replace(
                "\"detail\":\"You do not have permission to perform this operation.\"",
                "\"detail\":\"forged\""
            ) + "}",
            PREFIX.replace("\"code\":\"AUTHORIZATION_ERROR\"", "\"code\":\"FORGED\"") + "}",
            PREFIX.replace("\"source\":\"placement-platform\"", "\"source\":\"forged\"") + "}",
            PREFIX.replace(
                "https://contracts.placementportal.local/errors/ACCESS_DENIED",
                "https://contracts.placementportal.local/errors/FORGED"
            ) + "}"
        )

        for (body in invalid) {
            assertEquals(503, handle("application/problem+json", body).status.code, body)
        }
    }

    @Test
    fun everyRequiredProblemFieldIsRequired() {
        val fields = arrayOf(
            "type", "title", "status", "detail", "code", "numericCode", "errorName", "source",
            "requestId", "correlationId", "timestamp"
        )
        for (field in fields) {
            assertEquals(503, handle("application/problem+json", without(field)).status.code, field)
        }
    }

    @Test
    fun correlationAndScalarTypesAreValidated() {
        val invalid = arrayOf(
            "$PREFIX,\"status\":\"403\"}",
            "$PREFIX,\"numericCode\":900201.5}",
            "$PREFIX,\"requestId\":null}",
            "$PREFIX,\"correlationId\":null}",
            "$PREFIX,\"instance\":null}",
            "$PREFIX,\"violations\":null}"
        )
        for (body in invalid) {
            assertEquals(503, handle("application/problem+json", body).status.code, body)
        }
        assertEquals(503, handleWithCorrelation(null, validProblem()).status.code)
        assertEquals(503, handleWithCorrelation("not-a-uuid", validProblem()).status.code)
    }

    @Test
    fun missingResponseContentTypeIsNeverForwarded() {
        val exception = HttpClientResponseException(
            "downstream",
            HttpResponse.status<Any>(HttpStatus.FORBIDDEN).body(validProblem())
        )

        assertEquals(
            503,
            ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET<Any>("/api/v1/health").header("X-Correlation-Id", CORRELATION_ID),
                exception
            ).status.code
        )
    }

    @Test
    fun unsafeOptionalInstanceAndMessageKeyAreRejected() {
        val invalid = arrayOf(
            "$PREFIX,\"instance\":\"http://[invalid\"}",
            "$PREFIX,\"instance\":\"/${"x".repeat(257)}\"}",
            "$PREFIX,\"messageKey\":\"wrong.key\"}",
            "$PREFIX,\"messageKey\":17}"
        )

        for (body in invalid) {
            assertEquals(503, handle("application/problem+json", body).status.code, body)
        }
    }

    @Test
    fun malformedViolationsAreRejectedClosed() {
        val invalid = arrayOf(
            "$PREFIX,\"violations\":{}}",
            "$PREFIX,\"violations\":[1]}",
            "$PREFIX,\"violations\":[{\"message\":\"invalid\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"extra\":true}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":\"Errors.Bad\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"rejectedValue\":{}}]}",
            "$PREFIX,\"violations\":[{\"field\":\"password\",\"message\":\"ok\",\"rejectedValue\":\"secret\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"${"x".repeat(513)}\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":\"\"}]}"
        )
        for (body in invalid) {
            assertEquals(503, handle("application/problem+json", body).status.code, body)
        }

        val tooMany = StringBuilder(PREFIX).append(",\"violations\":[")
        for (index in 0 until 51) {
            if (index > 0) tooMany.append(',')
            tooMany.append("{\"field\":\"name\",\"message\":\"ok\"}")
        }
        tooMany.append("]}")
        assertEquals(503, handle("application/problem+json", tooMany.toString()).status.code)
    }

    @Test
    fun everyViolationShapeIsValidated() {
        val invalid = arrayOf(
            "$PREFIX,\"violations\":[{\"field\":\"\",\"message\":\"ok\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"\"}]}",
            "$PREFIX,\"violations\":[{\"field\":1,\"message\":\"ok\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":1}]}",
            "$PREFIX,\"violations\":[{\"field\":\"${"x".repeat(257)}\",\"message\":\"ok\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"rejectedValue\":\"${"x".repeat(129)}\"}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":1}]}",
            "$PREFIX,\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":\"bad Key\"}]}"
        )
        for (body in invalid) {
            assertEquals(503, handle("application/problem+json", body).status.code, body)
        }
    }

    companion object {
        private const val CORRELATION_ID = "00000000-0000-0000-0000-000000000001"
        private const val PREFIX = "{\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
            "\"title\":\"Access denied\",\"status\":403," +
            "\"detail\":\"You do not have permission to perform this operation.\"," +
            "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
            "\"source\":\"placement-platform\",\"requestId\":\"$CORRELATION_ID\"," +
            "\"correlationId\":\"$CORRELATION_ID\",\"timestamp\":\"2026-01-01T00:00:00Z\""

        private fun validProblem(): String = "$PREFIX}"

        private fun without(field: String): String = withoutFieldFromPrefix(field)

        private fun withoutFieldFromPrefix(field: String): String {
            val body = validProblem()
            return when (field) {
                "type" -> body.replace("\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\",", "")
                "title" -> body.replace("\"title\":\"Access denied\",", "")
                "status" -> body.replace("\"status\":403,", "")
                "detail" -> body.replace("\"detail\":\"You do not have permission to perform this operation.\",", "")
                "code" -> body.replace("\"code\":\"AUTHORIZATION_ERROR\",", "")
                "numericCode" -> body.replace("\"numericCode\":900201,", "")
                "errorName" -> body.replace("\"errorName\":\"ACCESS_DENIED\",", "")
                "source" -> body.replace("\"source\":\"placement-platform\",", "")
                "requestId" -> body.replace("\"requestId\":\"$CORRELATION_ID\",", "")
                "correlationId" -> body.replace("\"correlationId\":\"$CORRELATION_ID\",", "")
                "timestamp" -> body.replace(",\"timestamp\":\"2026-01-01T00:00:00Z\"", "")
                else -> body
            }
        }

        private fun handle(contentType: String, body: String): MutableHttpResponse<*> =
            handleWithCorrelation(CORRELATION_ID, contentType, body)

        private fun handleWithCorrelation(correlationId: String?, body: String): MutableHttpResponse<*> =
            handleWithCorrelation(correlationId, "application/problem+json", body)

        private fun handleWithCorrelation(
            correlationId: String?,
            contentType: String,
            body: String
        ): MutableHttpResponse<*> {
            val exception = HttpClientResponseException(
                "downstream",
                HttpResponse.status<Any>(HttpStatus.FORBIDDEN).contentType(contentType).body(body)
            )
            val request = if (correlationId == null) {
                HttpRequest.GET<Any>("/api/v1/health")
            } else {
                HttpRequest.GET<Any>("/api/v1/health").header("X-Correlation-Id", correlationId)
            }
            return ProblemDownstreamExceptionHandler().handle(request, exception)
        }
    }
}
