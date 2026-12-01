package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ProblemDetails;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.authentication.AuthorizationException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProblemAuthorizationExceptionHandlerTest {
    private static final String CORRELATION_ID = "00000000-0000-0000-0000-000000000098";

    @Test
    void forbiddenAuthorizationIsAccessDeniedEvenWithoutToken() {
        MutableHttpResponse<?> response = handle(HttpRequest.GET("/api/v1/health"),
                new AuthorizationException(Authentication.build("synthetic-subject", List.of(), Map.of())));

        assertEquals(403, response.getStatus().getCode());
        assertEquals("ACCESS_DENIED", body(response).errorName());
    }

    @Test
    void missingTokenRequiresAuthentication() {
        MutableHttpResponse<?> response = handle(HttpRequest.GET("/api/v1/health"),
                new AuthorizationException(null));

        assertEquals(401, response.getStatus().getCode());
        assertEquals("AUTHENTICATION_REQUIRED", body(response).errorName());
    }

    @Test
    void presentedTokenMapsNonForbiddenAuthorizationToInvalidToken() {
        MutableHttpResponse<?> response = handle(HttpRequest.GET("/api/v1/health")
                        .header("Authorization", "Bearer synthetic-invalid")
                        .header("X-Correlation-Id", CORRELATION_ID),
                new AuthorizationException(null));

        assertEquals(401, response.getStatus().getCode());
        assertEquals("INVALID_TOKEN", body(response).errorName());
        assertEquals(CORRELATION_ID, response.getHeaders().get("X-Correlation-Id"));
    }

    private static MutableHttpResponse<?> handle(HttpRequest<?> request, AuthorizationException exception) {
        return new ProblemAuthorizationExceptionHandler().handle(request, exception);
    }

    private static ProblemDetails body(MutableHttpResponse<?> response) {
        return (ProblemDetails) response.body();
    }
}
