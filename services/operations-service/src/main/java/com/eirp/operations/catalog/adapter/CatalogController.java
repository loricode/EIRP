package com.eirp.operations.catalog.adapter;

import com.eirp.operations.catalog.application.HealthMonitor;
import com.eirp.operations.catalog.domain.Catalog;
import com.eirp.operations.catalog.domain.Catalog.Impact;
import com.eirp.operations.catalog.domain.Component;
import com.eirp.operations.catalog.domain.Health;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/catalog/components")
class CatalogController {

    private final Catalog catalog;
    private final HealthMonitor monitor;

    CatalogController(Catalog catalog, HealthMonitor monitor) {
        this.catalog = catalog;
        this.monitor = monitor;
    }

    @GetMapping
    ComponentList list() {
        return new ComponentList(catalog.components().stream().map(this::view).toList());
    }

    @GetMapping("/{name}")
    ResponseEntity<ComponentView> find(@PathVariable String name) {
        return ResponseEntity.of(catalog.find(name).map(this::view));
    }

    @GetMapping("/{name}/impact")
    ResponseEntity<ImpactView> impact(@PathVariable String name) {
        return ResponseEntity.of(
                catalog.find(name).map(component -> new ImpactView(component.name(), catalog.impactOf(name))));
    }

    private ComponentView view(Component component) {
        return new ComponentView(
                component, monitor.healthOf(component.name()), monitor.versionOf(component.name()).orElse(null));
    }

    record ComponentList(List<ComponentView> items) {}

    record ComponentView(Component component, Health health, String version) {}

    record ImpactView(String component, List<Impact> affected) {}
}
