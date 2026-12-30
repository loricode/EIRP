package com.eirp.operations.catalog.domain;

import com.eirp.operations.catalog.domain.Component.Criticality;
import com.eirp.operations.catalog.domain.Component.Dependency;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Grafo de componentes. Admite dependencias circulares: cada recorrido visita un componente una sola vez. */
public final class Catalog {

    private final Map<String, Component> components = new LinkedHashMap<>();

    public Catalog(Collection<Component> definitions) {
        for (Component component : definitions) {
            if (components.put(component.name(), component) != null) {
                throw new IllegalArgumentException("Component declared twice: " + component.name());
            }
        }
        for (Component component : definitions) {
            for (Dependency dependency : component.dependencies()) {
                if (!components.containsKey(dependency.component())) {
                    throw new IllegalArgumentException(
                            component.name() + " depends on an unknown component: " + dependency.component());
                }
            }
        }
    }

    public Collection<Component> components() {
        return List.copyOf(components.values());
    }

    public Optional<Component> find(String name) {
        return Optional.ofNullable(components.get(name));
    }

    /**
     * Componentes afectados por la caída de otro, directa o indirectamente. Uno deja de funcionar si algún camino
     * hasta el caído es imprescindible en todos sus tramos.
     */
    public List<Impact> impactOf(String name) {
        Set<String> unavailable = reach(name, node -> dependents(node, d -> d.criticality() == Criticality.HARD));
        Set<String> affected = reach(name, node -> dependents(node, d -> true));
        return components.keySet().stream()
                .filter(affected::contains)
                .map(component -> new Impact(
                        component, unavailable.contains(component) ? Effect.UNAVAILABLE : Effect.DEGRADED))
                .toList();
    }

    /** Todo lo que necesita un componente, directa o indirectamente. */
    public Set<String> dependenciesOf(String name) {
        return reach(name, node -> find(node).stream()
                .flatMap(component -> component.dependencies().stream())
                .map(Dependency::component)
                .toList());
    }

    private List<String> dependents(String name, Predicate<Dependency> relevant) {
        return components.values().stream()
                .filter(component -> component.dependencies().stream()
                        .anyMatch(dependency -> dependency.component().equals(name) && relevant.test(dependency)))
                .map(Component::name)
                .toList();
    }

    private static Set<String> reach(String start, Function<String, List<String>> next) {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>(List.of(start));
        while (!pending.isEmpty()) {
            for (String node : next.apply(pending.poll())) {
                if (!node.equals(start) && seen.add(node)) {
                    pending.add(node);
                }
            }
        }
        return seen;
    }

    public record Impact(String component, Effect effect) {}

    public enum Effect {
        UNAVAILABLE,
        DEGRADED
    }
}
