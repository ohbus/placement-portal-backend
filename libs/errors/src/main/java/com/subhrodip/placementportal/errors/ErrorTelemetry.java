package com.subhrodip.placementportal.errors;

import java.util.LinkedHashMap;
import java.util.Map;

/** Produces bounded observability attributes without accepting request data as dimensions. */
public final class ErrorTelemetry {
    private ErrorTelemetry() {
    }

    public static Map<String, String> metricLabels(ErrorDefinition definition, String service) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("service", bounded(service, 80));
        labels.put("code", definition.code());
        labels.put("errorName", definition.errorName());
        labels.put("category", definition.category().name());
        labels.put("statusClass", Integer.toString(definition.httpStatus() / 100) + "xx");
        return Map.copyOf(labels);
    }

    public static Map<String, String> traceAttributes(ErrorDefinition definition, String operation) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("error.code", definition.code());
        attributes.put("error.name", definition.errorName());
        attributes.put("error.type", definition.layer().name());
        attributes.put("error.operation", bounded(operation, 120));
        return Map.copyOf(attributes);
    }

    private static String bounded(String value, int max) {
        if (value == null || value.isBlank()) return "unknown";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
