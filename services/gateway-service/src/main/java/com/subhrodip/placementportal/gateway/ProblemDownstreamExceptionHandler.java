package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.SensitiveDataSanitizer;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Singleton
public final class ProblemDownstreamExceptionHandler
        implements ExceptionHandler<HttpClientException, MutableHttpResponse<?>> {
    private static final String TYPE_BASE = "https://contracts.placementportal.local/errors/";
    private static final Set<String> ALLOWED_FIELDS = Set.of(
            "type", "title", "status", "detail", "instance", "code", "numericCode", "errorName", "source",
            "requestId", "timestamp", "messageKey", "correlationId", "violations");
    private static final Pattern MESSAGE_KEY_PATTERN =
            Pattern.compile("^[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*$");
    private static final JsonMapper JSON = JsonMapper.createDefault();

    @Override
    @SuppressWarnings("rawtypes")
    public MutableHttpResponse<?> handle(HttpRequest request, HttpClientException exception) {
        if (exception instanceof HttpClientResponseException responseException
                && responseException.getResponse().getContentType()
                .map(mediaType -> mediaType.getName())
                .filter("application/problem+json"::equalsIgnoreCase)
                .isPresent()) {
            String problem = responseException.getResponse().getBody(String.class).orElse("");
            if (isGoverned(problem, responseException.getStatus().getCode(),
                    request.getHeaders().get("X-Correlation-Id"))) {
                MutableHttpResponse<?> response = HttpResponse.status(responseException.getStatus())
                        .contentType("application/problem+json")
                        .body(problem);
                String correlationId = request.getHeaders().get("X-Correlation-Id");
                if (correlationId != null) {
                    response.header("X-Correlation-Id", correlationId);
                }
                return response;
            }
        }
        return ProblemResponses.of(ErrorCatalog.DEPENDENCY_UNAVAILABLE,
                request.getHeaders().get("X-Correlation-Id"));
    }

    private static boolean isGoverned(String body, int responseStatus, String expectedCorrelationId) {
        try {
            JsonNode problem = JSON.readValue(body, JsonNode.class);
            if (problem == null || !problem.isObject() || !hasOnlyAllowedFields(problem)
                    || !hasRequiredFields(problem)) {
                return false;
            }
            String errorName = text(problem, "errorName");
            var definition = ErrorCatalog.require(errorName);
            return responseStatus == definition.httpStatus()
                    && problem.get("status").getIntValue() == responseStatus
                    && definition.title().equals(text(problem, "title"))
                    && definition.safeDetail().equals(text(problem, "detail"))
                    && definition.code().equals(text(problem, "code"))
                    && definition.numericCode() == problem.get("numericCode").getIntValue()
                    && definition.source().equals(text(problem, "source"))
                    && (TYPE_BASE + errorName).equals(text(problem, "type"))
                    && isUuid(problem, "requestId")
                    && matchesCorrelation(problem, expectedCorrelationId)
                    && isTimestamp(problem, "timestamp")
                    && isOptionalInstance(problem)
                    && isOptionalMessageKey(problem, definition.messageKey())
                    && isOptionalViolations(problem);
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    private static boolean matchesCorrelation(JsonNode problem, String expectedCorrelationId) {
        if (expectedCorrelationId == null || !isCanonicalUuid(expectedCorrelationId)) {
            return false;
        }
        UUID requestId = UUID.fromString(expectedCorrelationId);
        if (!requestId.toString().equalsIgnoreCase(text(problem, "requestId"))) {
            return false;
        }
        return isUuid(problem, "correlationId")
                && requestId.toString().equalsIgnoreCase(text(problem, "correlationId"));
    }

    private static boolean isCanonicalUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static boolean hasOnlyAllowedFields(JsonNode problem) {
        for (var field : problem.entries()) {
            if (!ALLOWED_FIELDS.contains(field.getKey())) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasRequiredFields(JsonNode problem) {
        return present(problem, "type") && present(problem, "title") && present(problem, "status")
                && present(problem, "detail") && present(problem, "code")
                && present(problem, "numericCode") && present(problem, "errorName")
                && present(problem, "source") && present(problem, "requestId")
                && present(problem, "correlationId")
                && present(problem, "timestamp") && isInteger(problem.get("status"))
                && isInteger(problem.get("numericCode"));
    }

    private static String text(JsonNode problem, String field) {
        JsonNode value = problem.get(field);
        if (value == null || !value.isString() || value.getStringValue().isBlank()) {
            throw new IllegalArgumentException("invalid problem field: " + field);
        }
        return value.getStringValue();
    }

    private static boolean isUuid(JsonNode problem, String field) {
        String value = text(problem, field);
        UUID uuid = UUID.fromString(value);
        return uuid.toString().equalsIgnoreCase(value);
    }

    private static boolean isTimestamp(JsonNode problem, String field) {
        Instant.parse(text(problem, field));
        return true;
    }

    private static boolean isOptionalInstance(JsonNode problem) {
        JsonNode instance = problem.get("instance");
        if (instance == null) {
            return true;
        }
        if (!instance.isString() || instance.getStringValue().length() > 256
                || instance.getStringValue().chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        URI.create(instance.getStringValue());
        return true;
    }

    private static boolean isOptionalMessageKey(JsonNode problem, String expected) {
        JsonNode messageKey = problem.get("messageKey");
        return messageKey == null || (messageKey.isString() && expected.equals(messageKey.getStringValue()));
    }

    private static boolean isOptionalViolations(JsonNode problem) {
        JsonNode violations = problem.get("violations");
        if (violations == null) {
            return true;
        }
        if (!violations.isArray() || violations.size() > 50) {
            return false;
        }
        for (JsonNode violation : violations.values()) {
            if (!violation.isObject()) {
                return false;
            }
            Set<String> fields = new HashSet<>();
            for (var field : violation.entries()) {
                fields.add(field.getKey());
            }
            if (!Set.of("field", "message", "messageKey", "rejectedValue").containsAll(fields)
                    || !present(violation, "field") || !present(violation, "message")
                    || !violation.get("field").isString() || !violation.get("message").isString()
                    || violation.get("field").getStringValue().isBlank() || violation.get("message").getStringValue().isBlank()
                    || violation.get("field").getStringValue().length() > 256
                    || violation.get("message").getStringValue().length() > 512) {
                return false;
            }
            JsonNode messageKey = violation.get("messageKey");
            JsonNode rejectedValue = violation.get("rejectedValue");
            if (messageKey != null && !isCanonicalMessageKey(messageKey)
                    || rejectedValue != null && (!rejectedValue.isNull()
                    && (!rejectedValue.isString() || rejectedValue.getStringValue().length() > 128
                    || !SensitiveDataSanitizer.sanitize(
                    violation.get("field").getStringValue(), rejectedValue.getStringValue())
                    .equals(rejectedValue.getStringValue())))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isCanonicalMessageKey(JsonNode messageKey) {
        return messageKey.isString() && messageKey.getStringValue().length() >= 1
                && messageKey.getStringValue().length() <= 160
                && MESSAGE_KEY_PATTERN.matcher(messageKey.getStringValue()).matches();
    }

    private static boolean present(JsonNode object, String field) {
        JsonNode value = object.get(field);
        return value != null && !value.isNull();
    }

    private static boolean isInteger(JsonNode value) {
        if (value == null || !value.isNumber()) {
            return false;
        }
        Number number = value.getNumberValue();
        return number.doubleValue() == number.intValue();
    }
}
