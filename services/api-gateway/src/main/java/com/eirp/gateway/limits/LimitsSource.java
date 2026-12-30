package com.eirp.gateway.limits;

import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.BindHandler;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.NoUnboundElementsBindHandler;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.stereotype.Component;

/** Lee los límites de la configuración, al arrancar o cuando se pide aplicar un cambio. */
@Component
class LimitsSource {

    private static final String PREFIX = "eirp.limits";

    private final ConfigurableEnvironment environment;

    LimitsSource(ConfigurableEnvironment environment) {
        this.environment = environment;
    }

    Limits atStartup() {
        return read(environment);
    }

    /**
     * Repite la carga de la configuración en un entorno aparte. Así, un valor inválido o un servidor caído
     * no alteran nada de lo que ya usa el gateway.
     */
    Limits fromConfigServer() {
        StandardEnvironment fresh = new StandardEnvironment();
        fresh.getPropertySources().stream().map(PropertySource::getName).toList()
                .forEach(fresh.getPropertySources()::remove);
        environment.getPropertySources().stream()
                .filter(source -> !isReloaded(source.getName()))
                .forEach(fresh.getPropertySources()::addLast);
        ConfigDataEnvironmentPostProcessor.applyTo(fresh);
        if (fresh.getPropertySources().stream().noneMatch(source -> source.getName().startsWith("configserver:"))) {
            throw new ConfigServerUnavailableException();
        }
        return read(fresh);
    }

    private static boolean isReloaded(String source) {
        return source.startsWith("configserver:")
                || source.startsWith("Config resource")
                || source.equals("configurationProperties");
    }

    private static Limits read(ConfigurableEnvironment source) {
        try {
            // Un nombre mal escrito también es un error: si no, se aplicaría otro límite sin avisar.
            return Binder.get(source)
                    .bind(PREFIX, Bindable.of(Limits.class), new NoUnboundElementsBindHandler(BindHandler.DEFAULT, ignored -> true))
                    .orElseThrow(() -> new InvalidLimitsException("There are no limits", null));
        } catch (BindException e) {
            throw new InvalidLimitsException(describe(e), e);
        }
    }

    private static String describe(BindException error) {
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return error.getName() + ": " + root.getMessage();
    }

    static class InvalidLimitsException extends RuntimeException {
        InvalidLimitsException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static class ConfigServerUnavailableException extends RuntimeException {}
}
