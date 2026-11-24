package com.subhrodip.placementportal.errors;

import java.util.Objects;

/** Runtime failure carrying only a catalog identity; the cause remains internal. */
public class GovernedException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient ErrorDefinition definition;
    private final transient ErrorDiagnostics diagnostics;

    public GovernedException(ErrorDefinition definition) {
        this(definition, null, ErrorDiagnostics.empty());
    }

    public GovernedException(ErrorDefinition definition, Throwable cause) {
        this(definition, cause, ErrorDiagnostics.empty());
    }

    public GovernedException(ErrorDefinition definition, Throwable cause, ErrorDiagnostics diagnostics) {
        super(requireCatalogBacked(definition).errorName(), cause);
        this.definition = definition;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public ErrorDefinition definition() {
        return definition;
    }

    public ErrorDiagnostics diagnostics() {
        return diagnostics;
    }

    private static ErrorDefinition requireCatalogBacked(ErrorDefinition definition) {
        if (!ErrorCatalog.contains(definition)) {
            throw new IllegalArgumentException("definition is not catalog-backed");
        }
        return definition;
    }
}
