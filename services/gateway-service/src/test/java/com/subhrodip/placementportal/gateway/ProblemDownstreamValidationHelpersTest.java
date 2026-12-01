package com.subhrodip.placementportal.gateway;

import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the closed-world validator's pure helpers at their edge values. */
class ProblemDownstreamValidationHelpersTest {
    private static final String ID = "00000000-0000-0000-0000-000000000001";
    private static final JsonMapper JSON = JsonMapper.createDefault();

    @Test
    void correlationMatcherRejectsEveryUntrustedIdentityShape() throws Exception {
        JsonNode valid = node("{\"requestId\":\"" + ID + "\",\"correlationId\":\"" + ID + "\"}");
        JsonNode mismatchedRequest = node("{\"requestId\":\"00000000-0000-0000-0000-000000000002\","
                + "\"correlationId\":\"" + ID + "\"}");
        JsonNode mismatchedCorrelation = node("{\"requestId\":\"" + ID + "\","
                + "\"correlationId\":\"00000000-0000-0000-0000-000000000002\"}");
        JsonNode malformedCorrelation = node("{\"requestId\":\"" + ID + "\",\"correlationId\":17}");

        assertTrue(invoke("matchesCorrelation", valid, ID));
        assertFalse(invoke("matchesCorrelation", valid, null));
        assertFalse(invoke("matchesCorrelation", valid, "not-a-uuid"));
        assertFalse(invoke("matchesCorrelation", mismatchedRequest, ID));
        assertFalse(invoke("matchesCorrelation", mismatchedCorrelation, ID));
        assertThrowsRuntime(() -> invoke("matchesCorrelation", malformedCorrelation, ID));
    }

    @Test
    void governedPredicateHandlesEmptyAndNonObjectDocuments() throws Exception {
        assertFalse(invokeGoverned(null, 403, ID));
        assertFalse(invokeGoverned("null", 403, ID));
        assertFalse(invokeGoverned("[]", 403, ID));
        assertFalse(invokeGoverned("not-json", 403, ID));
    }

    @Test
    void optionalInstanceAndMessageKeyHaveExplicitSafeAndUnsafeForms() throws Exception {
        JsonNode object = node("{}");
        JsonNode nullValue = node("{\"instance\":null}");
        JsonNode validInstance = node("{\"instance\":\"/api/v1/health\"}");
        JsonNode controlInstance = node("{\"instance\":\"\\u0001\"}");
        JsonNode invalidUri = node("{\"instance\":\"http://[bad\"}");

        assertTrue(invoke("isOptionalInstance", object));
        assertFalse(invoke("isOptionalInstance", nullValue));
        assertTrue(invoke("isOptionalInstance", validInstance));
        assertFalse(invoke("isOptionalInstance", controlInstance));
        assertThrowsRuntime(() -> invoke("isOptionalInstance", invalidUri));

        assertTrue(invoke("isOptionalMessageKey", object, "errors.authorization.denied"));
        assertTrue(invoke("isOptionalMessageKey", node("{\"messageKey\":\"errors.authorization.denied\"}"),
                "errors.authorization.denied"));
        assertFalse(invoke("isOptionalMessageKey", node("{\"messageKey\":\"wrong.key\"}"),
                "errors.authorization.denied"));
        assertFalse(invoke("isOptionalMessageKey", node("{\"messageKey\":17}"),
                "errors.authorization.denied"));
    }

    @Test
    void integerAndMessageKeyPredicatesRejectNonCanonicalValues() throws Exception {
        assertFalse(invoke("isInteger", (JsonNode) null));
        assertFalse(invoke("isInteger", node("\"403\"")));
        assertTrue(invoke("isInteger", node("403")));
        assertTrue(invoke("isInteger", node("403.0")));
        assertFalse(invoke("isInteger", node("403.5")));

        assertTrue(invoke("isCanonicalMessageKey", node("\"errors.authorization.denied\"")));
        assertFalse(invoke("isCanonicalMessageKey", node("\"Errors.Bad\"")));
        assertFalse(invoke("isCanonicalMessageKey", node("\"bad key\"")));
        assertFalse(invoke("isCanonicalMessageKey", node("17")));
        assertFalse(invoke("isCanonicalMessageKey", node("\"" + "x".repeat(161) + "\"")));

        assertThrowsRuntime(() -> invokeText(node("{}"), "missing"));
        assertThrowsRuntime(() -> invokeText(node("{\"field\":17}"), "field"));
        assertThrowsRuntime(() -> invokeText(node("{\"field\":\" \"}"), "field"));
    }

    @Test
    void rejectsNonCanonicalIdentifiersAndIncompleteViolations() throws Exception {
        String shortened = "0-0-0-0-1";
        assertFalse(invoke("matchesCorrelation", node("{\"requestId\":\"" + ID
                + "\",\"correlationId\":\"" + shortened + "\"}"), ID));
        assertFalse(invoke("isOptionalViolations", node(
                "{\"violations\":[{\"field\":\"name\"}]}")));
        assertFalse(invoke("isOptionalViolations", node(
                "{\"violations\":[{\"message\":\"invalid\"}]}")));
        assertTrue(invoke("isOptionalViolations", node(
                "{\"violations\":[{\"field\":\"name\",\"message\":\"invalid\","
                        + "\"rejectedValue\":null}]}")));
        assertTrue(invoke("isOptionalViolations", node(
                "{\"violations\":[{\"field\":\"name\",\"message\":\"invalid\"}]}")));
    }

    private static JsonNode node(String json) throws Exception {
        return JSON.readValue(json, JsonNode.class);
    }

    private static boolean invoke(String name, Object... args) throws Exception {
        Method method;
        if (name.equals("isGoverned")) {
            method = ProblemDownstreamExceptionHandler.class.getDeclaredMethod(name, String.class, int.class,
                    String.class);
        } else if (name.equals("matchesCorrelation")) {
            method = ProblemDownstreamExceptionHandler.class.getDeclaredMethod(name, JsonNode.class, String.class);
        } else if (name.equals("isOptionalMessageKey")) {
            method = ProblemDownstreamExceptionHandler.class.getDeclaredMethod(name, JsonNode.class, String.class);
        } else {
            method = ProblemDownstreamExceptionHandler.class.getDeclaredMethod(name, JsonNode.class);
        }
        method.setAccessible(true);
        return (boolean) method.invoke(null, args);
    }

    private static boolean invokeGoverned(String body, int status, String correlation) throws Exception {
        Method method = ProblemDownstreamExceptionHandler.class.getDeclaredMethod("isGoverned", String.class,
                int.class, String.class);
        method.setAccessible(true);
        return (boolean) method.invoke(null, body, status, correlation);
    }

    private static String invokeText(JsonNode object, String field) throws Exception {
        Method method = ProblemDownstreamExceptionHandler.class.getDeclaredMethod("text", JsonNode.class,
                String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, object, field);
    }

    private static void assertThrowsRuntime(ThrowingAction action) {
        InvocationTargetException exception = assertThrows(InvocationTargetException.class, action::run);
        assertInstanceOf(RuntimeException.class, exception.getCause());
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws Exception;
    }
}
