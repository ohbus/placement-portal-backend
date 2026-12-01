package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.junit.jupiter.api.Test;

import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProblemDownstreamExceptionHandlerEdgeTest {
    private static final String CORRELATION_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PREFIX = "{\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\","
            + "\"title\":\"Access denied\",\"status\":403,"
            + "\"detail\":\"You do not have permission to perform this operation.\","
            + "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\","
            + "\"source\":\"placement-platform\",\"requestId\":\"" + CORRELATION_ID + "\","
            + "\"correlationId\":\"" + CORRELATION_ID + "\",\"timestamp\":\"2026-01-01T00:00:00Z\"";

    @Test
    void rejectsStatusMismatchAndNonCanonicalRequestIdentifier() {
        HttpClientResponseException exception = new HttpClientResponseException("downstream",
                HttpResponse.status(HttpStatus.BAD_REQUEST).contentType("application/problem+json")
                        .body(validProblem()));
        assertEquals(503, new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/").header("X-Correlation-Id", CORRELATION_ID), exception)
                .getStatus().getCode());
        String shortened = validProblem().replace("\"requestId\":\"" + CORRELATION_ID + "\"",
                "\"requestId\":\"0-0-0-0-1\"");
        assertEquals(503, handle("application/problem+json", shortened).getStatus().getCode());
    }

    @Test
    void wrongContentTypeNeverPassesThroughBody() {
        MutableHttpResponse<?> response = handle("text/plain", validProblem());

        assertEquals(503, response.getStatus().getCode());
    }

    @Test
    void governedProblemCanContainSafeOptionalFields() {
        String body = PREFIX + ",\"instance\":\"/api/v1/topology\",\"messageKey\":\"errors.authorization.denied\","
                + "\"violations\":[{\"field\":\"name\",\"message\":\"invalid\","
                + "\"messageKey\":\"errors.validation.invalid\",\"rejectedValue\":\"plain\"}]}";

        MutableHttpResponse<?> response = handle("application/problem+json", body);

        assertEquals(403, response.getStatus().getCode());
    }

    @Test
    void malformedAndIdentityMismatchesAreDependencyFailures() {
        String[] invalid = {
                "not-json",
                "null",
                "[]",
                PREFIX.replace("\"status\":403", "\"status\":403.5") + "}",
                PREFIX.replace("\"errorName\":\"ACCESS_DENIED\"", "\"errorName\":\"NO_SUCH_ERROR\"") + "}",
                PREFIX.replace("\"title\":\"Access denied\"", "\"title\":\"forged\"") + "}",
                PREFIX.replace("\"numericCode\":900201", "\"numericCode\":900202") + "}",
                PREFIX.replace("\"requestId\":\"" + CORRELATION_ID + "\"", "\"requestId\":\"not-a-uuid\"") + "}",
                PREFIX.replace("\"timestamp\":\"2026-01-01T00:00:00Z\"", "\"timestamp\":\"yesterday\"") + "}",
                PREFIX + ",\"extra\":true}",
                PREFIX.replace("\"correlationId\":\"" + CORRELATION_ID + "\"", "\"correlationId\":\"00000000-0000-0000-0000-000000000002\"") + "}",
                PREFIX.replace("\"detail\":\"You do not have permission to perform this operation.\"",
                        "\"detail\":\"forged\"") + "}",
                PREFIX.replace("\"code\":\"AUTHORIZATION_ERROR\"", "\"code\":\"FORGED\"") + "}",
                PREFIX.replace("\"source\":\"placement-platform\"", "\"source\":\"forged\"") + "}",
                PREFIX.replace("https://contracts.placementportal.local/errors/ACCESS_DENIED",
                        "https://contracts.placementportal.local/errors/FORGED") + "}",
        };

        for (String body : invalid) {
            assertEquals(503, handle("application/problem+json", body).getStatus().getCode(), body);
        }
    }

    @Test
    void everyRequiredProblemFieldIsRequired() {
        String[] fields = {
                "type", "title", "status", "detail", "code", "numericCode", "errorName", "source",
                "requestId", "correlationId", "timestamp"
        };
        for (String field : fields) {
            assertEquals(503, handle("application/problem+json", without(field)).getStatus().getCode(), field);
        }
    }

    @Test
    void correlationAndScalarTypesAreValidated() {
        String[] invalid = {
                PREFIX + ",\"status\":\"403\"}",
                PREFIX + ",\"numericCode\":900201.5}",
                PREFIX + ",\"requestId\":null}",
                PREFIX + ",\"correlationId\":null}",
                PREFIX + ",\"instance\":null}",
                PREFIX + ",\"violations\":null}",
        };
        for (String body : invalid) {
            assertEquals(503, handle("application/problem+json", body).getStatus().getCode(), body);
        }
        assertEquals(503, handleWithCorrelation(null, validProblem()).getStatus().getCode());
        assertEquals(503, handleWithCorrelation("not-a-uuid", validProblem()).getStatus().getCode());
    }

    @Test
    void missingResponseContentTypeIsNeverForwarded() {
        HttpClientResponseException exception = new HttpClientResponseException("downstream",
                HttpResponse.status(HttpStatus.FORBIDDEN).body(validProblem()));

        assertEquals(503, new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health").header("X-Correlation-Id", CORRELATION_ID), exception)
                .getStatus().getCode());
    }

    @Test
    void unsafeOptionalInstanceAndMessageKeyAreRejected() {
        String[] invalid = {
                PREFIX + ",\"instance\":\"http://[invalid\"}",
                PREFIX + ",\"instance\":\"/" + "x".repeat(257) + "\"}",
                PREFIX + ",\"messageKey\":\"wrong.key\"}",
                PREFIX + ",\"messageKey\":17}",
        };

        for (String body : invalid) {
            assertEquals(503, handle("application/problem+json", body).getStatus().getCode(), body);
        }
    }

    @Test
    void malformedViolationsAreRejectedClosed() {
        String[] invalid = {
                PREFIX + ",\"violations\":{}}",
                PREFIX + ",\"violations\":[1]}",
                PREFIX + ",\"violations\":[{\"message\":\"invalid\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"extra\":true}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":\"Errors.Bad\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"rejectedValue\":{}}]}",
                PREFIX + ",\"violations\":[{\"field\":\"password\",\"message\":\"ok\",\"rejectedValue\":\"secret\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"" + "x".repeat(513) + "\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":\"\"}]}",
        };
        for (String body : invalid) {
            assertEquals(503, handle("application/problem+json", body).getStatus().getCode(), body);
        }

        StringBuilder tooMany = new StringBuilder(PREFIX).append(",\"violations\":[");
        IntStream.range(0, 51).forEach(index -> {
            if (index > 0) tooMany.append(',');
            tooMany.append("{\"field\":\"name\",\"message\":\"ok\"}");
        });
        tooMany.append("]}");
        assertEquals(503, handle("application/problem+json", tooMany.toString()).getStatus().getCode());
    }

    @Test
    void everyViolationShapeIsValidated() {
        String[] invalid = {
                PREFIX + ",\"violations\":[{\"field\":\"\",\"message\":\"ok\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"\"}]}",
                PREFIX + ",\"violations\":[{\"field\":1,\"message\":\"ok\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":1}]}",
                PREFIX + ",\"violations\":[{\"field\":\"" + "x".repeat(257) + "\",\"message\":\"ok\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"rejectedValue\":\""
                        + "x".repeat(129) + "\"}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":1}]}",
                PREFIX + ",\"violations\":[{\"field\":\"name\",\"message\":\"ok\",\"messageKey\":\"bad Key\"}]}",
        };
        for (String body : invalid) {
            assertEquals(503, handle("application/problem+json", body).getStatus().getCode(), body);
        }
    }

    private static String validProblem() {
        return PREFIX + "}";
    }

    private static String without(String field) {
        return withoutFieldFromPrefix(field);
    }

    private static String withoutFieldFromPrefix(String field) {
        String body = validProblem();
        return switch (field) {
            case "type" -> body.replace("\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\",", "");
            case "title" -> body.replace("\"title\":\"Access denied\",", "");
            case "status" -> body.replace("\"status\":403,", "");
            case "detail" -> body.replace("\"detail\":\"You do not have permission to perform this operation.\",", "");
            case "code" -> body.replace("\"code\":\"AUTHORIZATION_ERROR\",", "");
            case "numericCode" -> body.replace("\"numericCode\":900201,", "");
            case "errorName" -> body.replace("\"errorName\":\"ACCESS_DENIED\",", "");
            case "source" -> body.replace("\"source\":\"placement-platform\",", "");
            case "requestId" -> body.replace("\"requestId\":\"" + CORRELATION_ID + "\",", "");
            case "correlationId" -> body.replace("\"correlationId\":\"" + CORRELATION_ID + "\",", "");
            case "timestamp" -> body.replace(",\"timestamp\":\"2026-01-01T00:00:00Z\"", "");
            default -> body;
        };
    }

    private static MutableHttpResponse<?> handle(String contentType, String body) {
        return handleWithCorrelation(CORRELATION_ID, contentType, body);
    }

    private static MutableHttpResponse<?> handleWithCorrelation(String correlationId, String body) {
        return handleWithCorrelation(correlationId, "application/problem+json", body);
    }

    private static MutableHttpResponse<?> handleWithCorrelation(String correlationId, String contentType, String body) {
        HttpClientResponseException exception = new HttpClientResponseException(
                "downstream", HttpResponse.status(HttpStatus.FORBIDDEN).contentType(contentType).body(body));
        HttpRequest<?> request = correlationId == null
                ? HttpRequest.GET("/api/v1/health")
                : HttpRequest.GET("/api/v1/health").header("X-Correlation-Id", correlationId);
        return new ProblemDownstreamExceptionHandler().handle(request, exception);
    }
}
