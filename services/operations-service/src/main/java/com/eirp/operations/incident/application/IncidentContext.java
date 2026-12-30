package com.eirp.operations.incident.application;

import com.eirp.operations.catalog.domain.Catalog.Impact;
import com.eirp.operations.catalog.domain.Component.Criticality;
import com.eirp.operations.catalog.domain.Health;
import java.util.List;

/**
 * Lo que se sabía al abrir el incidente. No cambia después.
 *
 * @param openFailures fallos pendientes de decisión, o nulo si no pudo consultarse
 * @param version versión del componente, o nula si no se conoce
 */
public record IncidentContext(
        boolean inCatalog,
        String owner,
        String runbook,
        String version,
        List<DependencyHealth> dependencies,
        List<Impact> impact,
        Long openFailures) {

    public record DependencyHealth(String component, Criticality criticality, Health.Status health) {}
}
