package com.eirp.operations.adapter.telemetry;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import net.ttddyy.observation.tracing.DataSourceBaseContext;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

@Configuration
class TelemetryConfiguration {

    /** Descarta el ruido: sondeos periódicos, comprobaciones de salud y consultas SQL que no son de una operación. */
    @Bean
    ObservationPredicate usefulObservations() {
        return (name, context) -> {
            if (name.startsWith("tasks.scheduled")) {
                return false;
            }
            if (context instanceof ServerRequestObservationContext request && request.getCarrier() != null) {
                return !request.getCarrier().getRequestURI().startsWith("/actuator");
            }
            return !(context instanceof DataSourceBaseContext) || belongsToAnOperation(context);
        };
    }

    private static boolean belongsToAnOperation(Observation.Context context) {
        return context.getParentObservation() instanceof Observation parent && !parent.isNoop();
    }

    @Bean
    InitializingBean logExport(OpenTelemetry telemetry) {
        return () -> OpenTelemetryAppender.install(telemetry);
    }
}
