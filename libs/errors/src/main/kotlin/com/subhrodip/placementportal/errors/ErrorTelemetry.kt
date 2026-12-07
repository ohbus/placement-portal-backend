package com.subhrodip.placementportal.errors

class ErrorTelemetry private constructor() {
    companion object {
        @JvmStatic fun metricLabels(definition: ErrorDefinition, service: String?): Map<String, String> = mapOf(
            "service" to bounded(service, 80), "code" to definition.code, "errorName" to definition.errorName,
            "category" to definition.category.name, "statusClass" to "${definition.httpStatus / 100}xx",
        )
        @JvmStatic fun traceAttributes(definition: ErrorDefinition, operation: String?): Map<String, String> = mapOf(
            "error.code" to definition.code, "error.name" to definition.errorName,
            "error.type" to definition.layer.name, "error.operation" to bounded(operation, 120),
        )
        private fun bounded(value: String?, max: Int): String = if (value.isNullOrBlank()) "unknown" else value.take(max)
    }
}
