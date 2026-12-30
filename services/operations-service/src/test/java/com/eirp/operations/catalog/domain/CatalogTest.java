package com.eirp.operations.catalog.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eirp.operations.catalog.domain.Catalog.Effect;
import com.eirp.operations.catalog.domain.Catalog.Impact;
import com.eirp.operations.catalog.domain.Component.Criticality;
import com.eirp.operations.catalog.domain.Component.Dependency;
import java.util.List;
import org.junit.jupiter.api.Test;

class CatalogTest {

    @Test
    void impactIsUnavailableOnlyThroughHardDependencies() {
        Catalog catalog = new Catalog(List.of(
                component("shop", hard("orders")),
                component("report", soft("orders")),
                component("mail", hard("report")),
                component("orders", hard("database")),
                component("database")));

        assertThat(catalog.impactOf("database")).containsExactly(
                new Impact("shop", Effect.UNAVAILABLE),
                new Impact("report", Effect.DEGRADED),
                new Impact("mail", Effect.DEGRADED),
                new Impact("orders", Effect.UNAVAILABLE));
        assertThat(catalog.impactOf("shop")).isEmpty();
        assertThat(catalog.dependenciesOf("mail")).containsExactly("report", "orders", "database");
    }

    @Test
    void theWorstPathDecides() {
        Catalog catalog = new Catalog(List.of(
                component("shop", soft("database"), hard("orders")),
                component("orders", hard("database")),
                component("database")));

        assertThat(catalog.impactOf("database")).contains(new Impact("shop", Effect.UNAVAILABLE));
    }

    @Test
    void circularDependenciesFinish() {
        Catalog catalog = new Catalog(List.of(
                component("a", hard("b")), component("b", soft("a")), component("c", hard("a"))));

        assertThat(catalog.impactOf("a"))
                .containsExactly(new Impact("b", Effect.DEGRADED), new Impact("c", Effect.UNAVAILABLE));
        assertThat(catalog.dependenciesOf("a")).containsExactly("b");
    }

    @Test
    void rejectsAnIncoherentCatalog() {
        assertThatThrownBy(() -> new Catalog(List.of(component("a", hard("databse")))))
                .hasMessage("a depends on an unknown component: databse");
        assertThatThrownBy(() -> new Catalog(List.of(component("a"), component("a"))))
                .hasMessage("Component declared twice: a");
        assertThatThrownBy(() -> new Component("a", Component.Kind.SERVICE, "x", " ", "x", null))
                .hasMessage("a: owner is required");
    }

    private static Component component(String name, Dependency... dependencies) {
        return new Component(name, Component.Kind.SERVICE, "x", "x", "x", List.of(dependencies));
    }

    private static Dependency hard(String name) {
        return new Dependency(name, Criticality.HARD);
    }

    private static Dependency soft(String name) {
        return new Dependency(name, Criticality.SOFT);
    }
}
