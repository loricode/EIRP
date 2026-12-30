package com.eirp.gateway.telemetry;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.observation.ObservationPredicate;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.logs.LogLimits;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.opentelemetry.autoconfigure.logging.SdkLoggerProviderBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.http.server.observation.ServerRequestObservationContext;

@Configuration
class TelemetryConfiguration {

    /** Descarta las comprobaciones de salud. */
    @Bean
    ObservationPredicate usefulObservations() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext request)
                || request.getCarrier() == null
                || !request.getCarrier().getRequestURI().startsWith("/actuator");
    }

    @Bean
    InitializingBean logExport(OpenTelemetry telemetry) {
        return () -> OpenTelemetryAppender.install(telemetry);
    }

    /**
     * Una pila completa ocupa más de 20 KB. Durante una caída hay una por error, y Loki rechazaría la consulta
     * que hace falta para diagnosticarla. La consola las conserva enteras.
     */
    @Bean
    SdkLoggerProviderBuilderCustomizer shortStackTraces() {
        return logs -> logs.setLogLimits(() -> LogLimits.builder().setMaxAttributeValueLength(2_000).build());
    }

    /** Vale 1 si arrancó con la configuración central y 0 si usa los valores incluidos en su versión. */
    @Bean
    MeterBinder configurationOrigin(ConfigurableEnvironment environment) {
        boolean central = environment.getPropertySources().stream()
                .anyMatch(source -> source.getName().startsWith("configserver:"));
        if (!central) {
            LoggerFactory.getLogger(TelemetryConfiguration.class)
                    .warn("Central configuration not available: using the values packaged with this version");
        }
        return registry -> Gauge.builder("eirp.config.central", () -> central ? 1 : 0).register(registry);
    }
}
