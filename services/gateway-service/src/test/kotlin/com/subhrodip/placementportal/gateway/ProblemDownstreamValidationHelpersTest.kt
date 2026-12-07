package com.subhrodip.placementportal.gateway

import io.micronaut.json.JsonMapper
import io.micronaut.json.tree.JsonNode
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Exercises the closed-world validator's pure helpers at their edge values. */
internal class ProblemDownstreamValidationHelpersTest {
    @Test
    fun correlationMatcherRejectsEveryUntrustedIdentityShape() {
        val valid = node("{\"requestId\":\"$ID\",\"correlationId\":\"$ID\"}")
        val mismatchedRequest = node(
            "{\"requestId\":\"00000000-0000-0000-0000-000000000002\",\"correlationId\":\"$ID\"}"
        )
        val mismatchedCorrelation = node(
            "{\"requestId\":\"$ID\",\"correlationId\":\"00000000-0000-0000-0000-000000000002\"}"
        )
        val malformedCorrelation = node("{\"requestId\":\"$ID\",\"correlationId\":17}")

        assertTrue(ProblemDownstreamExceptionHandler.matchesCorrelation(valid, ID))
        assertFalse(ProblemDownstreamExceptionHandler.matchesCorrelation(valid, null))
        assertFalse(ProblemDownstreamExceptionHandler.matchesCorrelation(valid, "not-a-uuid"))
        assertFalse(ProblemDownstreamExceptionHandler.matchesCorrelation(mismatchedRequest, ID))
        assertFalse(ProblemDownstreamExceptionHandler.matchesCorrelation(mismatchedCorrelation, ID))
        assertThrows(RuntimeException::class.java) {
            ProblemDownstreamExceptionHandler.matchesCorrelation(malformedCorrelation, ID)
        }
    }

    @Test
    fun governedPredicateHandlesEmptyAndNonObjectDocuments() {
        assertFalse(ProblemDownstreamExceptionHandler.isGoverned(null, 403, ID))
        assertFalse(ProblemDownstreamExceptionHandler.isGoverned("null", 403, ID))
        assertFalse(ProblemDownstreamExceptionHandler.isGoverned("[]", 403, ID))
        assertFalse(ProblemDownstreamExceptionHandler.isGoverned("not-json", 403, ID))
    }

    @Test
    fun optionalInstanceAndMessageKeyHaveExplicitSafeAndUnsafeForms() {
        val emptyObject = node("{}")
        val nullValue = node("{\"instance\":null}")
        val validInstance = node("{\"instance\":\"/api/v1/health\"}")
        val controlInstance = node("{\"instance\":\"\\u0001\"}")
        val invalidUri = node("{\"instance\":\"http://[bad\"}")

        assertTrue(ProblemDownstreamExceptionHandler.isOptionalInstance(emptyObject))
        assertFalse(ProblemDownstreamExceptionHandler.isOptionalInstance(nullValue))
        assertTrue(ProblemDownstreamExceptionHandler.isOptionalInstance(validInstance))
        assertFalse(ProblemDownstreamExceptionHandler.isOptionalInstance(controlInstance))
        assertThrows(RuntimeException::class.java) {
            ProblemDownstreamExceptionHandler.isOptionalInstance(invalidUri)
        }

        assertTrue(ProblemDownstreamExceptionHandler.isOptionalMessageKey(emptyObject, "errors.authorization.denied"))
        assertTrue(
            ProblemDownstreamExceptionHandler.isOptionalMessageKey(
                node("{\"messageKey\":\"errors.authorization.denied\"}"),
                "errors.authorization.denied"
            )
        )
        assertFalse(
            ProblemDownstreamExceptionHandler.isOptionalMessageKey(
                node("{\"messageKey\":\"wrong.key\"}"),
                "errors.authorization.denied"
            )
        )
        assertFalse(
            ProblemDownstreamExceptionHandler.isOptionalMessageKey(
                node("{\"messageKey\":17}"),
                "errors.authorization.denied"
            )
        )
    }

    @Test
    fun integerAndMessageKeyPredicatesRejectNonCanonicalValues() {
        assertFalse(ProblemDownstreamExceptionHandler.isInteger(null))
        assertFalse(ProblemDownstreamExceptionHandler.isInteger(node("\"403\"")))
        assertTrue(ProblemDownstreamExceptionHandler.isInteger(node("403")))
        assertTrue(ProblemDownstreamExceptionHandler.isInteger(node("403.0")))
        assertFalse(ProblemDownstreamExceptionHandler.isInteger(node("403.5")))

        assertTrue(ProblemDownstreamExceptionHandler.isCanonicalMessageKey(node("\"errors.authorization.denied\"")))
        assertFalse(ProblemDownstreamExceptionHandler.isCanonicalMessageKey(node("\"Errors.Bad\"")))
        assertFalse(ProblemDownstreamExceptionHandler.isCanonicalMessageKey(node("\"bad key\"")))
        assertFalse(ProblemDownstreamExceptionHandler.isCanonicalMessageKey(node("17")))
        assertFalse(ProblemDownstreamExceptionHandler.isCanonicalMessageKey(node("\"${"x".repeat(161)}\"")))

        assertThrows(RuntimeException::class.java) {
            ProblemDownstreamExceptionHandler.text(node("{}"), "missing")
        }
        assertThrows(RuntimeException::class.java) {
            ProblemDownstreamExceptionHandler.text(node("{\"field\":17}"), "field")
        }
        assertThrows(RuntimeException::class.java) {
            ProblemDownstreamExceptionHandler.text(node("{\"field\":\" \"}"), "field")
        }
    }

    @Test
    fun rejectsNonCanonicalIdentifiersAndIncompleteViolations() {
        val shortened = "0-0-0-0-1"
        assertFalse(
            ProblemDownstreamExceptionHandler.matchesCorrelation(
                node("{\"requestId\":\"$ID\",\"correlationId\":\"$shortened\"}"),
                ID
            )
        )
        assertFalse(
            ProblemDownstreamExceptionHandler.isOptionalViolations(
                node("{\"violations\":[{\"field\":\"name\"}]}")
            )
        )
        assertTrue(
            ProblemDownstreamExceptionHandler.isOptionalViolations(
                node("{\"violations\":[{\"field\":\"name\",\"message\":\"invalid\",\"rejectedValue\":null}]}")
            )
        )
        assertTrue(
            ProblemDownstreamExceptionHandler.isOptionalViolations(
                node("{\"violations\":[{\"field\":\"name\",\"message\":\"invalid\"}]}")
            )
        )
    }

    companion object {
        private const val ID = "00000000-0000-0000-0000-000000000001"
        private val JSON = JsonMapper.createDefault()

        private fun node(json: String): JsonNode = JSON.readValue(json, JsonNode::class.java)!!
    }
}
