package com.eirp.operations.catalog.domain;

import java.util.List;
import java.util.Objects;

/** Servicio de la plataforma o pieza de infraestructura que otros usan. */
public record Component(
        String name, Kind kind, String description, String owner, String runbook, List<Dependency> dependencies) {

    public Component {
        requireText(name, "name", name);
        Objects.requireNonNull(kind, () -> name + ": kind is required");
        requireText(description, "description", name);
        requireText(owner, "owner", name);
        requireText(runbook, "runbook", name);
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
    }

    private static void requireText(String value, String field, String component) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(component + ": " + field + " is required");
        }
    }

    public enum Kind {
        SERVICE,
        INFRASTRUCTURE
    }

    public record Dependency(String component, Criticality criticality) {
        public Dependency {
            Objects.requireNonNull(component, "component is required in every dependency");
            Objects.requireNonNull(criticality, () -> component + ": criticality is required");
        }
    }

    public enum Criticality {
        /** Sin ella no puede hacer su trabajo. */
        HARD,
        /** Sigue funcionando con limitaciones. */
        SOFT
    }
}
