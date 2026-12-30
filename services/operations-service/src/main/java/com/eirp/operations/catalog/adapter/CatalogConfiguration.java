package com.eirp.operations.catalog.adapter;

import com.eirp.operations.catalog.application.HealthMonitor;
import com.eirp.operations.catalog.domain.Catalog;
import com.eirp.operations.catalog.domain.Component;
import com.eirp.operations.catalog.domain.Health;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.io.IOException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

@Configuration
class CatalogConfiguration {

    @Bean
    Catalog catalog() throws IOException {
        return read(new ClassPathResource("catalog/components.yaml"));
    }

    /** Se lee aparte de la configuración: nada externo debe poder cambiar el catálogo que se revisó. */
    static Catalog read(Resource file) throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        new YamlPropertySourceLoader().load("catalog", file).forEach(sources::addLast);
        return new Catalog(new Binder(ConfigurationPropertySources.from(sources))
                .bind("components", Bindable.listOf(Component.class))
                .get());
    }

    /** Desconocida es NaN: ni responde ni está caído. */
    @Bean
    MeterBinder componentHealth(Catalog catalog, HealthMonitor monitor) {
        return registry -> catalog.components().forEach(component -> Gauge.builder(
                        "eirp.component.up", () -> value(monitor.healthOf(component.name()).status()))
                .tag("component", component.name())
                .description("1 if the component answers, 0 if it does not")
                .register(registry));
    }

    private static double value(Health.Status status) {
        return switch (status) {
            case UP -> 1;
            case DOWN -> 0;
            case UNKNOWN -> Double.NaN;
        };
    }
}
