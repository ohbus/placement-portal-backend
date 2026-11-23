package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpStatus;

import java.net.URI;
import java.util.List;
import java.util.Map;

public record ProblemDetails(
        String type,
        String title,
        int status,
        String detail,
        String instance,
        String correlationId,
        List<Map<String, Object>> errors) {

    public static ProblemDetails of(HttpStatus status, String detail, String correlationId) {
        return new ProblemDetails(
                URI.create("https://errors.placementportal.local/" + status.getCode()).toString(),
                status.getReason(),
                status.getCode(),
                detail,
                null,
                correlationId,
                List.of());
    }
}
