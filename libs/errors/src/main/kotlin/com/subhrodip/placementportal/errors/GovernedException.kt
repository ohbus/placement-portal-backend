package com.subhrodip.placementportal.errors

import java.util.Objects

open class GovernedException @JvmOverloads constructor(
    val definition: ErrorDefinition,
    cause: Throwable? = null,
    val diagnostics: ErrorDiagnostics = ErrorDiagnostics.empty(),
) : RuntimeException(requireCatalogBacked(definition).errorName, cause) {
    init { Objects.requireNonNull(diagnostics, "diagnostics") }
    fun definition() = definition
    fun diagnostics() = diagnostics
    companion object {
        private fun requireCatalogBacked(definition: ErrorDefinition): ErrorDefinition {
            require(ErrorCatalog.contains(definition)) { "definition is not catalog-backed" }
            return definition
        }
    }
}
