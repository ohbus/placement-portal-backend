package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.SensitiveDataSanitizer
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.server.exceptions.ExceptionHandler
import io.micronaut.json.JsonMapper
import io.micronaut.json.tree.JsonNode
import jakarta.inject.Singleton
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.regex.Pattern

@Singleton
class ProblemDownstreamExceptionHandler : ExceptionHandler<HttpClientException, MutableHttpResponse<*>> {
    override fun handle(request: HttpRequest<*>, exception: HttpClientException): MutableHttpResponse<*> {
        val correlationId = request.headers["X-Correlation-Id"]
        if (exception is HttpClientResponseException &&
            exception.response.contentType
                .map { it.name }
                .filter { it.equals("application/problem+json", ignoreCase = true) }
                .isPresent
        ) {
            val problem = exception.response.getBody(String::class.java).orElse("")
            if (isGoverned(problem, exception.status.code, correlationId)) {
                val response = HttpResponse.status<Any>(exception.status)
                    .contentType("application/problem+json")
                    .body(problem)
                response.header("X-Correlation-Id", correlationId!!)
                return response
            }
        }
        return ProblemResponses.of(ErrorCatalog.DEPENDENCY_UNAVAILABLE, correlationId)
    }

    companion object {
        private const val TYPE_BASE = "https://contracts.placementportal.local/errors/"
        private val ALLOWED_FIELDS = setOf(
            "type", "title", "status", "detail", "instance", "code", "numericCode", "errorName", "source",
            "requestId", "timestamp", "messageKey", "correlationId", "violations"
        )
        private val MESSAGE_KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*$")
        private val VIOLATION_FIELDS = setOf("field", "message", "messageKey", "rejectedValue")
        private val JSON = JsonMapper.createDefault()

        internal fun isGoverned(body: String?, responseStatus: Int, expectedCorrelationId: String?): Boolean {
            if (body == null) {
                return false
            }
            return try {
                val problem = JSON.readValue(body, JsonNode::class.java)
                if (problem == null || !problem.isObject || !hasOnlyAllowedFields(problem) || !hasRequiredFields(problem)) {
                    return false
                }
                val errorName = text(problem, "errorName")
                val definition = ErrorCatalog.require(errorName)
                Instant.parse(text(problem, "timestamp"))
                responseStatus == definition.httpStatus() &&
                    problem["status"]!!.intValue == responseStatus &&
                    definition.title() == text(problem, "title") &&
                    definition.safeDetail() == text(problem, "detail") &&
                    definition.code() == text(problem, "code") &&
                    definition.numericCode() == problem["numericCode"]!!.intValue &&
                    definition.source() == text(problem, "source") &&
                    (TYPE_BASE + errorName) == text(problem, "type") &&
                    isUuid(problem, "requestId") &&
                    matchesCorrelation(problem, expectedCorrelationId) &&
                    isOptionalInstance(problem) &&
                    isOptionalMessageKey(problem, definition.messageKey()) &&
                    isOptionalViolations(problem)
            } catch (_: IOException) {
                false
            } catch (_: RuntimeException) {
                false
            }
        }

        internal fun matchesCorrelation(problem: JsonNode, expectedCorrelationId: String?): Boolean {
            if (expectedCorrelationId == null || !isCanonicalUuid(expectedCorrelationId)) {
                return false
            }
            val requestId = UUID.fromString(expectedCorrelationId)
            if (!requestId.toString().equals(text(problem, "requestId"), ignoreCase = true)) {
                return false
            }
            return isUuid(problem, "correlationId") &&
                requestId.toString().equals(text(problem, "correlationId"), ignoreCase = true)
        }

        private fun isCanonicalUuid(value: String): Boolean {
            return try {
                UUID.fromString(value).toString().equals(value, ignoreCase = true)
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        private fun hasOnlyAllowedFields(problem: JsonNode): Boolean {
            for (field in problem.entries()) {
                if (field.key !in ALLOWED_FIELDS) {
                    return false
                }
            }
            return true
        }

        private fun hasRequiredFields(problem: JsonNode): Boolean {
            return present(problem, "type") && present(problem, "title") && present(problem, "status") &&
                present(problem, "detail") && present(problem, "code") &&
                present(problem, "numericCode") && present(problem, "errorName") &&
                present(problem, "source") && present(problem, "requestId") &&
                present(problem, "correlationId") &&
                present(problem, "timestamp") && isInteger(problem["status"]) &&
                isInteger(problem["numericCode"])
        }

        internal fun text(problem: JsonNode, field: String): String {
            val value = problem[field]
            if (value == null || !value.isString || value.stringValue.isBlank()) {
                throw IllegalArgumentException("invalid problem field: $field")
            }
            return value.stringValue
        }

        private fun isUuid(problem: JsonNode, field: String): Boolean {
            val value = text(problem, field)
            val uuid = UUID.fromString(value)
            return uuid.toString().equals(value, ignoreCase = true)
        }

        internal fun isOptionalInstance(problem: JsonNode): Boolean {
            val instance = problem["instance"] ?: return true
            if (!instance.isString || instance.stringValue.length > 256 ||
                instance.stringValue.chars().anyMatch(Character::isISOControl)
            ) {
                return false
            }
            URI.create(instance.stringValue)
            return true
        }

        internal fun isOptionalMessageKey(problem: JsonNode, expected: String?): Boolean {
            val messageKey = problem["messageKey"]
            return messageKey == null || (messageKey.isString && expected == messageKey.stringValue)
        }

        internal fun isOptionalViolations(problem: JsonNode): Boolean {
            val violations = problem["violations"] ?: return true
            if (!violations.isArray || violations.size() > 50) {
                return false
            }
            for (violation in violations.values()) {
                if (!violation.isObject) {
                    return false
                }
                val fields = HashSet<String>()
                for (field in violation.entries()) {
                    fields.add(field.key)
                }
                val fieldNode = violation["field"]
                val messageNode = violation["message"]
                if (!VIOLATION_FIELDS.containsAll(fields) ||
                    fieldNode == null || messageNode == null ||
                    !fieldNode.isString || !messageNode.isString ||
                    fieldNode.stringValue.isBlank() || messageNode.stringValue.isBlank() ||
                    fieldNode.stringValue.length > 256 ||
                    messageNode.stringValue.length > 512
                ) {
                    return false
                }
                val messageKey = violation["messageKey"]
                val rejectedValue = violation["rejectedValue"]
                if ((messageKey != null && !isCanonicalMessageKey(messageKey)) ||
                    (rejectedValue != null && !rejectedValue.isNull &&
                        (!rejectedValue.isString || rejectedValue.stringValue.length > 128 ||
                            SensitiveDataSanitizer.sanitize(
                                fieldNode.stringValue,
                                rejectedValue.stringValue
                            ) != rejectedValue.stringValue))
                ) {
                    return false
                }
            }
            return true
        }

        internal fun isCanonicalMessageKey(messageKey: JsonNode): Boolean {
            return messageKey.isString && messageKey.stringValue.length in 1..160 &&
                MESSAGE_KEY_PATTERN.matcher(messageKey.stringValue).matches()
        }

        private fun present(objectNode: JsonNode, field: String): Boolean {
            val value = objectNode[field]
            return value != null && !value.isNull
        }

        internal fun isInteger(value: JsonNode?): Boolean {
            if (value == null || !value.isNumber) {
                return false
            }
            val number = value.numberValue
            return number.toDouble() == number.toInt().toDouble()
        }
    }
}
